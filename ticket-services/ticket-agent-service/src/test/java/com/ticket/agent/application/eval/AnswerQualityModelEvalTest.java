package com.ticket.agent.application.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.application.AiRoundRecorder;
import com.ticket.agent.application.guard.AnswerJudgeService;
import com.ticket.agent.application.guard.EvidenceGate;
import com.ticket.agent.infrastructure.ai.AiModelRegistry;
import com.ticket.agent.infrastructure.ai.AiToolRoundAdvisor;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.tool.DefaultToolCallingManager;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 端到端真实模型答案质量评测：显式设置 TICKET_AI_EVAL=true 与 AI_API_KEY 后才运行，
 * 用当前 chat 模型 + 检索门槛 + 生成后裁判跑 41 道可答题与 3 道无答案题，
 * 保存拒答率、误拒率、幻觉率与逐题明细到 target/answer-quality-model.json。
 * 密钥只从环境变量读取，不打印、不落盘。
 */
class AnswerQualityModelEvalTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    @DisplayName("真实 chat 模型 44 题端到端评测：检索门槛 + 生成 + 裁判 + 三分类")
    void evaluatesRealModelAnswerQuality() throws Exception {
        String apiKey = EvalModelFixtures.envOrDefault("TICKET_AI_EVAL_API_KEY",
                EvalModelFixtures.envOrDefault("AI_API_KEY", ""));
        assumeTrue("true".equalsIgnoreCase(EvalModelFixtures.envOrDefault("TICKET_AI_EVAL", "false"))
                        && !apiKey.isBlank(),
                "未开启 TICKET_AI_EVAL 或未配置 AI_API_KEY，跳过真实模型答案质量评测");

        AgentAiProperties properties = new AgentAiProperties();
        AgentAiProperties modelProperties = new AgentAiProperties();
        String model = EvalModelFixtures.envOrDefault("AI_MODEL", "deepseek-chat");
        String judgeModel = EvalModelFixtures.envOrDefault("ANSWER_JUDGE_MODEL", "");
        properties.getGuard().setJudgeModel(judgeModel);
        EvalModelFixtures.configureEmbeddingProvider(properties);
        AgentAiProperties.ModelSpec spec = new AgentAiProperties.ModelSpec();
        spec.setId(model);
        spec.setModel(model);
        spec.setBaseUrl(EvalModelFixtures.envOrDefault("AI_BASE_URL", "https://api.deepseek.com"));
        spec.setApiKey(apiKey);
        spec.setTemperature(Double.parseDouble(EvalModelFixtures.envOrDefault("TICKET_AI_EVAL_TEMPERATURE", "0.0")));
        modelProperties.setDefaultModel(model);
        modelProperties.setModels(List.of(spec));

        EmbeddingModel embedding = EvalModelFixtures.embeddingFromEnv(properties);
        RagEvalFixtures.Assembly assembly = RagEvalFixtures.assemble(embedding, properties);
        AiModelRegistry registry = new AiModelRegistry(modelProperties,
                DefaultToolCallingManager.builder().build(),
                new AiToolRoundAdvisor(new AiRoundRecorder(null)));
        AnswerJudgeService judgeService = new AnswerJudgeService(registry, properties,
                Executors.newVirtualThreadPerTaskExecutor());
        AnswerQualityEvaluator evaluator = new AnswerQualityEvaluator(assembly.retriever(), assembly.knowledgeBase(),
                registry, new EvidenceGate(properties), judgeService, properties);

        AnswerQualityReport report = evaluator.evaluate();

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("date", LocalDate.now().toString());
        output.put("answerModel", model);
        output.put("judgeModel", judgeModel.isBlank() ? model : judgeModel);
        output.put("embeddingProvider", EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_PROVIDER",
                System.getenv("TICKET_AI_EMBEDDING_BASE_URL") == null ? "local" : "openai"));
        output.put("embeddingModel", EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_MODEL",
                System.getenv("TICKET_AI_EMBEDDING_BASE_URL") == null ? "local-hash" : "qwen3-embedding:0.6b"));
        output.put("embeddingDimensions", embedding.embed("维度探测").length);
        output.put("chunkCount", assembly.knowledgeBase().allChunks().size());
        output.put("answerableQuestions", report.answerableQuestions());
        output.put("noAnswerQuestions", report.noAnswerQuestions());
        output.put("hallucinated", report.hallucinated());
        output.put("refusedNoAnswer", report.refusedNoAnswer());
        output.put("misRefused", report.misRefused());
        output.put("refusalRate", round(report.refusalRate()));
        output.put("misRefusalRate", round(report.misRefusalRate()));
        output.put("hallucinationRate", round(report.hallucinationRate()));
        output.put("overallRefusalRate", round(report.overallRefusalRate()));
        List<Map<String, Object>> details = new ArrayList<>();
        for (AnswerQualityReport.VerdictDetail detail : report.details()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("question", detail.question());
            row.put("noAnswer", detail.noAnswer());
            row.put("quality", detail.quality().name());
            row.put("answerPreview", detail.answerPreview());
            details.add(row);
        }
        output.put("details", details);

        Path result = Path.of("target", "answer-quality-model.json");
        Files.createDirectories(result.getParent());
        Files.writeString(result, OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(output),
                StandardCharsets.UTF_8);
        System.out.printf("Answer quality model eval: refusalRate=%.4f misRefusalRate=%.4f hallucinationRate=%.4f%n",
                report.refusalRate(), report.misRefusalRate(), report.hallucinationRate());
        System.out.println("[ANSWER-QUALITY] 结果已写入 " + result.toAbsolutePath());

        assertThat(report.answerableQuestions()).isEqualTo(41);
        assertThat(report.noAnswerQuestions()).isEqualTo(3);
    }

    private double round(double value) {
        return Math.round(value * 10000D) / 10000D;
    }
}
