package com.ticket.agent.application.eval;

import com.ticket.agent.domain.model.AssistantType;
import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.infrastructure.ai.AiChatClientProvider;
import com.ticket.agent.infrastructure.ai.AssistantPrompts;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 拒答率 / 幻觉率评测器：对「可答题 + 无答案题」各生成一次规则助手回答，再用 {@link AnswerQualityClassifier}
 * 做确定性三分类。
 * <p>
 * 无模型时回答走 {@link KnowledgeBase#formatOfflineAnswer} 的降级原文，得到的是<b>检索层的拒答/幻觉贡献</b>
 * （无答案题是否仍召回无关片段）；配置模型后走真实规则助手，才是端到端的拒答/幻觉率。
 * </p>
 */
@Service
public class AnswerQualityEvaluator {

    private static final Logger log = LoggerFactory.getLogger(AnswerQualityEvaluator.class);

    private static final int TOP_K = 3;

    private static final int PREVIEW_LENGTH = 60;

    private static final String NO_ANSWER_RESOURCE = "eval/rag-no-answer.txt";

    private final HybridRetriever retriever;

    private final KnowledgeBase knowledgeBase;

    private final AiChatClientProvider chatClientProvider;

    public AnswerQualityEvaluator(HybridRetriever retriever, KnowledgeBase knowledgeBase,
                                   AiChatClientProvider chatClientProvider) {
        this.retriever = retriever;
        this.knowledgeBase = knowledgeBase;
        this.chatClientProvider = chatClientProvider;
    }

    public AnswerQualityReport evaluate() {
        List<RagEvalCase> answerable = new RagEvalDataset().cases();
        List<String> noAnswer = loadNoAnswer();
        // 无模型时回答走检索层降级原文，报告标注 offline；有模型时走真实规则助手
        Optional<ChatClient> client = chatClientProvider.client();

        List<AnswerQualityReport.VerdictDetail> details = new ArrayList<>(answerable.size() + noAnswer.size());
        int hallucinated = 0;
        int refusedNoAnswer = 0;
        int misRefused = 0;
        for (RagEvalCase evalCase : answerable) {
            AnswerQualityReport.VerdictDetail detail = verdict(evalCase.question(), evalCase.expectedKeywords(), false, client);
            details.add(detail);
            if (detail.quality() == AnswerQuality.HALLUCINATED) {
                hallucinated++;
            } else if (detail.quality() == AnswerQuality.REFUSED) {
                misRefused++;
            }
        }
        for (String question : noAnswer) {
            AnswerQualityReport.VerdictDetail detail = verdict(question, List.of(), true, client);
            details.add(detail);
            if (detail.quality() == AnswerQuality.REFUSED) {
                refusedNoAnswer++;
            }
        }
        return new AnswerQualityReport(client.isEmpty() ? "offline" : "model", answerable.size(), noAnswer.size(),
                hallucinated, refusedNoAnswer, misRefused, details);
    }

    private AnswerQualityReport.VerdictDetail verdict(String question, List<String> expectedKeywords,
                                                       boolean noAnswer, Optional<ChatClient> client) {
        List<KnowledgeChunk> chunks = retriever.retrieve(question, TOP_K).knowledgeChunks();
        String answer = client.map(chatClient -> generate(chatClient, question, chunks)).
                orElseGet(() -> knowledgeBase.formatOfflineAnswer(question, chunks));
        AnswerQuality quality = AnswerQualityClassifier.classify(answer, expectedKeywords);
        return new AnswerQualityReport.VerdictDetail(question, noAnswer, quality, preview(answer));
    }

    private String generate(ChatClient client, String question, List<KnowledgeChunk> chunks) {
        return client.prompt().
                system(AssistantPrompts.systemPrompt(AssistantType.RULE, knowledgeBase.formatContext(chunks))).
                user(question).
                call().
                content();
    }

    private List<String> loadNoAnswer() {
        try {
            return new ClassPathResource(NO_ANSWER_RESOURCE).getContentAsString(StandardCharsets.UTF_8).
                    lines().filter(line -> !line.isBlank()).toList();
        } catch (IOException e) {
            log.warn("无答案题集读取失败：{}", NO_ANSWER_RESOURCE, e);
            return List.of();
        }
    }

    private String preview(String answer) {
        if (answer == null) {
            return "";
        }
        String singleLine = answer.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= PREVIEW_LENGTH ? singleLine : singleLine.substring(0, PREVIEW_LENGTH) + "…";
    }
}
