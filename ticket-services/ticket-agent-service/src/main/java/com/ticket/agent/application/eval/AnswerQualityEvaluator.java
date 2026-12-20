package com.ticket.agent.application.eval;

import com.ticket.agent.application.guard.AnswerJudgeService;
import com.ticket.agent.application.guard.EvidenceGate;
import com.ticket.agent.application.guard.JudgeOutcome;
import com.ticket.agent.application.guard.JudgeVerdict;
import com.ticket.agent.domain.model.AssistantType;
import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.infrastructure.ai.AiModelRegistry;
import com.ticket.agent.infrastructure.ai.AssistantPrompts;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import com.ticket.agent.infrastructure.rag.RagResult;
import lombok.RequiredArgsConstructor;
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
 * 拒答率 / 幻觉率 / 误拒率评测器：对「41 道可答题 + 3 道无答案题」走与线上一致的规则助手链路
 * （检索证据门槛 → 模型生成（无模型时降级原文）→ 生成后模型裁判），再用 {@link AnswerQualityClassifier}
 * 做确定性三分类。
 * <p>
 * 无模型时回答走 {@link KnowledgeBase#formatOfflineAnswer} 的降级原文，得到的是<b>检索门槛层的拒答/误拒贡献</b>；
 * 配置模型后同时启用裁判，才是端到端的拒答/幻觉/误拒指标。
 * </p>
 */
@Service
@RequiredArgsConstructor
public class AnswerQualityEvaluator {

    private static final Logger log = LoggerFactory.getLogger(AnswerQualityEvaluator.class);

    private static final int TOP_K = 3;

    private static final int PREVIEW_LENGTH = 60;

    private static final String NO_ANSWER_RESOURCE = "eval/rag-no-answer.txt";

    private final HybridRetriever retriever;

    private final KnowledgeBase knowledgeBase;

    private final AiModelRegistry modelRegistry;

    private final EvidenceGate evidenceGate;

    private final AnswerJudgeService answerJudgeService;

    private final AgentAiProperties properties;

    public AnswerQualityReport evaluate() {
        return evaluate(new RagEvalDataset().cases(), loadNoAnswer());
    }

    /**
     * 允许调用方替换题集，用于冻结 hard no-answer 等独立口径的端到端评测。
     */
    public AnswerQualityReport evaluate(List<RagEvalCase> answerable, List<String> noAnswer) {
        Optional<ChatClient> client = modelRegistry.defaultClient();
        Optional<String> modelId = modelRegistry.resolve(null);

        List<AnswerQualityReport.VerdictDetail> details = new ArrayList<>(answerable.size() + noAnswer.size());
        int hallucinated = 0;
        int refusedNoAnswer = 0;
        int misRefused = 0;
        for (RagEvalCase evalCase : answerable) {
            AnswerQualityReport.VerdictDetail detail = verdict(evalCase.question(), evalCase.expectedKeywords(),
                    false, client, modelId);
            details.add(detail);
            if (detail.quality() == AnswerQuality.HALLUCINATED) {
                hallucinated++;
            } else if (detail.quality() == AnswerQuality.REFUSED) {
                misRefused++;
            }
        }
        for (String question : noAnswer) {
            AnswerQualityReport.VerdictDetail detail = verdict(question, List.of(), true, client, modelId);
            details.add(detail);
            if (detail.quality() == AnswerQuality.REFUSED) {
                refusedNoAnswer++;
            }
        }
        return new AnswerQualityReport(client.isEmpty() ? "offline" : modelId.orElse("model"),
                answerable.size(), noAnswer.size(), hallucinated, refusedNoAnswer, misRefused, details);
    }

    private AnswerQualityReport.VerdictDetail verdict(String question, List<String> expectedKeywords,
                                                       boolean noAnswer, Optional<ChatClient> client,
                                                       Optional<String> modelId) {
        RagResult result = retriever.retrieve(question, TOP_K);
        List<KnowledgeChunk> chunks = result.knowledgeChunks();
        EvidenceGate.GateResult gate = evidenceGate.evaluate(result);
        String answer;
        if (!gate.allowed()) {
            answer = properties.getGuard().getRefusalReply();
        } else {
            answer = client.map(chatClient -> generate(chatClient, question, chunks)).
                    orElseGet(() -> knowledgeBase.formatOfflineAnswer(question, chunks));
            if (client.isPresent() && !chunks.isEmpty() && properties.getGuard().isEnabled()) {
                JudgeOutcome outcome = answerJudgeService.judge(question, answer, evidence(chunks),
                        modelId.orElse(""));
                if (outcome.judged() && outcome.verdict() == JudgeVerdict.UNSUPPORTED) {
                    answer = properties.getGuard().getRefusalReply();
                } else if (outcome.judged() && outcome.verdict() == JudgeVerdict.PARTIAL) {
                    answer = answer + properties.getGuard().getPartialNotice();
                }
            }
        }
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

    private List<String> evidence(List<KnowledgeChunk> chunks) {
        return chunks.stream().map(chunk -> "【" + chunk.title() + "】\n" + chunk.content()).toList();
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
