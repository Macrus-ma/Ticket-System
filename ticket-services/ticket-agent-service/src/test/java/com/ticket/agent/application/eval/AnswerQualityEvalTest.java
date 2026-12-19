package com.ticket.agent.application.eval;

import com.ticket.agent.application.guard.AnswerJudgeService;
import com.ticket.agent.application.guard.EvidenceGate;
import com.ticket.agent.infrastructure.ai.AiModelRegistry;
import com.ticket.agent.infrastructure.ai.AiToolRoundAdvisor;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.embedding.LocalHashEmbeddingModel;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 拒答率 / 幻觉率离线评测：本地哈希 embedding、无模型，回答走 {@code formatOfflineAnswer} 降级原文。
 * <p>
 * 这里量的是<b>检索层的拒答/幻觉贡献</b>：无答案题是否仍召回无关片段导致「给出无关原文」。
 * 端到端的真实模型拒答/幻觉率需在运行服务里调用 {@link AnswerQualityEvaluator}（有模型时自动走规则助手）。
 * </p>
 */
class AnswerQualityEvalTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    @DisplayName("离线拒答/幻觉指标与评测集题数一致：可答 41 题、无答案 3 题")
    void measuresRetrievalLevelRefusalAndHallucination() throws IOException {
        AgentAiProperties properties = new AgentAiProperties();
        RagEvalFixtures.Assembly assembly = RagEvalFixtures.assemble(
                new LocalHashEmbeddingModel(properties.getEmbedding().getDimensions()), properties);
        // 空配置的模型注册表 → 无可用模型，评测走离线降级原文（与传 null 的旧写法等价）
        AiModelRegistry registry = new AiModelRegistry(new AgentAiProperties(),
                DefaultToolCallingManager.builder().build(),
                new AiToolRoundAdvisor(new com.ticket.agent.application.AiRoundRecorder(null)));
        AnswerJudgeService judgeService = new AnswerJudgeService(registry, properties,
                Executors.newVirtualThreadPerTaskExecutor());
        AnswerQualityEvaluator evaluator = new AnswerQualityEvaluator(
                assembly.retriever(), assembly.knowledgeBase(), registry,
                new EvidenceGate(properties), judgeService, properties);
        AnswerQualityReport report = evaluator.evaluate();

        assertThat(report.answerableQuestions()).as("可答题数").isEqualTo(41);
        assertThat(report.noAnswerQuestions()).as("无答案题数").isEqualTo(3);

        System.out.println(renderMarkdown(report));
        Path output = Path.of("target", "answer-quality-baseline.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, renderJson(report), StandardCharsets.UTF_8);
        System.out.println("[ANSWER-QUALITY] 结果已写入 " + output.toAbsolutePath());
    }

    private String renderMarkdown(AnswerQualityReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append("## 拒答率 / 幻觉率（").append(report.model()).append("）\n\n");
        sb.append(String.format(Locale.ROOT,
                "- 可答题 %d：幻觉 %d（%.4f）、误拒答 %d%n",
                report.answerableQuestions(), report.hallucinated(), report.hallucinationRate(), report.misRefused()));
        sb.append(String.format(Locale.ROOT,
                "- 无答案题 %d：正确拒答 %d（%.4f）%n",
                report.noAnswerQuestions(), report.refusedNoAnswer(), report.refusalRate()));
        sb.append(String.format(Locale.ROOT,
                "- 误拒率 %.4f、全体拒答率 %.4f%n", report.misRefusalRate(), report.overallRefusalRate()));
        sb.append("\n### 明细（无答案题 + 被误分类的可答题）\n\n");
        for (AnswerQualityReport.VerdictDetail detail : report.details()) {
            if (detail.noAnswer() || detail.quality() != AnswerQuality.GROUNDED) {
                sb.append("- [").append(detail.quality()).append("] ").
                        append(detail.question()).append("  → ").append(detail.answerPreview()).append('\n');
            }
        }
        return sb.toString();
    }

    /** 结果 JSON 直接序列化报告对象，手拼字符串容易漏引号/逗号 */
    private String renderJson(AnswerQualityReport report) {
        return OBJECT_MAPPER.writerWithDefaultPrettyPrinter().
                writeValueAsString(new AnswerQualityJson("AnswerQualityEvalTest", report.model(),
                        report.answerableQuestions(), report.noAnswerQuestions(), report.hallucinated(),
                        report.refusedNoAnswer(), report.misRefused(),
                        report.hallucinationRate(), report.refusalRate(),
                        report.misRefusalRate(), report.overallRefusalRate()));
    }

    private record AnswerQualityJson(String generatedBy, String model, int answerableQuestions,
                                     int noAnswerQuestions, int hallucinated, int refusedNoAnswer,
                                     int misRefused, double hallucinationRate, double refusalRate,
                                     double misRefusalRate, double overallRefusalRate) {
    }
}
