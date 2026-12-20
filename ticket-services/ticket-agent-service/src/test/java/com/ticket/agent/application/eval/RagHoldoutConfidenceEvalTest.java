package com.ticket.agent.application.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.application.eval.RagConfidenceReportSupport.ConfidentReport;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.embedding.LocalHashEmbeddingModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 100 题报告留出集（权重调参后复测）的检索评估：旧 5 题只作为阈值校准集，不再用它报 Recall 点估计；
 * 本测试输出 Recall@3、MRR、HitRate@3、FullRecall@3 的 95% 置信区间（二值用 Wilson、均值用 bootstrap），
 * 并保存可审计 JSON 供文档引用。
 */
class RagHoldoutConfidenceEvalTest {

    private static final String HOLDOUT_DATASET = "eval/rag-holdout-eval.jsonl";
    private static final String MAIN_DATASET = "eval/rag-qa.jsonl";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    @DisplayName("本地哈希为 100 题留出集输出点估计与 95% 置信区间")
    void localHashHoldoutReportsConfidence() throws Exception {
        AgentAiProperties properties = new AgentAiProperties();
        RagEvalFixtures.Assembly assembly = RagEvalFixtures.assemble(
                new LocalHashEmbeddingModel(properties.getEmbedding().getDimensions()), properties);
        ConfidentReport holdout = RagConfidenceReportSupport.evaluate(new RagEvalDataset(HOLDOUT_DATASET),
                assembly.retriever());
        ConfidentReport main = RagConfidenceReportSupport.evaluate(new RagEvalDataset(MAIN_DATASET),
                assembly.retriever());

        Path output = Path.of("target", "rag-holdout-eval-local-hash.json");
        Files.writeString(output, renderJson("local-hash", "local-hash", properties.getEmbedding().getDimensions(),
                assembly.knowledgeBase().allChunks().size(), holdout, main), StandardCharsets.UTF_8);

        RagConfidenceReportSupport.assertWellFormed(holdout, 100);
        System.out.println("[RAG-HOLDOUT] 结果已写入 " + output.toAbsolutePath());
    }

    @Test
    @DisplayName("真实 Ollama embedding 为 100 题留出集输出点估计与 95% 置信区间")
    void realEmbeddingHoldoutReportsConfidence() throws Exception {
        String apiKey = System.getenv("TICKET_AI_EMBEDDING_API_KEY");
        assumeTrue(apiKey != null && !apiKey.isBlank(),
                "未设置 TICKET_AI_EMBEDDING_API_KEY，跳过真实 embedding 留出集置信区间评测");

        AgentAiProperties properties = new AgentAiProperties();
        EmbeddingModel embedding = new OpenAiEmbeddingModel(OpenAiEmbeddingOptions.builder().
                model(envOrDefault("TICKET_AI_EMBEDDING_MODEL", "qwen3-embedding:0.6b")).
                baseUrl(envOrDefault("TICKET_AI_EMBEDDING_BASE_URL", "http://127.0.0.1:11434/v1")).
                apiKey(apiKey.trim()).
                build());
        RagEvalFixtures.Assembly assembly = RagEvalFixtures.assemble(embedding, properties);
        ConfidentReport holdout = RagConfidenceReportSupport.evaluate(new RagEvalDataset(HOLDOUT_DATASET),
                assembly.retriever());
        ConfidentReport main = RagConfidenceReportSupport.evaluate(new RagEvalDataset(MAIN_DATASET),
                assembly.retriever());

        int dimensions = embedding.embed("维度探测").length;
        Path output = Path.of("target", "rag-holdout-eval-openai.json");
        Files.writeString(output, renderJson(
                envOrDefault("TICKET_AI_EMBEDDING_PROVIDER", "ollama"),
                envOrDefault("TICKET_AI_EMBEDDING_MODEL", "qwen3-embedding:0.6b"),
                dimensions, assembly.knowledgeBase().allChunks().size(), holdout, main), StandardCharsets.UTF_8);

        RagConfidenceReportSupport.assertWellFormed(holdout, 100);
        System.out.printf("[RAG-HOLDOUT] N=%d recall@3=%.4f [%.4f, %.4f] hitRate@3=%.4f [%.4f, %.4f] mrr=%.4f [%.4f, %.4f]%n",
                holdout.totalQuestions(), holdout.recallAtK(), holdout.recallInterval().lower(),
                holdout.recallInterval().upper(), holdout.hitRateAtK(), holdout.hitInterval().lower(),
                holdout.hitInterval().upper(), holdout.mrr(), holdout.mrrInterval().lower(),
                holdout.mrrInterval().upper());
    }

    private String renderJson(String provider, String model, int dimensions, int chunkCount,
                              ConfidentReport holdout, ConfidentReport main) throws Exception {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("generatedBy", "RagHoldoutConfidenceEvalTest");
        root.put("date", LocalDate.now().toString());
        root.put("provider", provider);
        root.put("model", model);
        root.put("dimensions", dimensions);
        root.put("chunkCount", chunkCount);
        root.put("k", RagConfidenceReportSupport.K);
        root.put("topK", RagConfidenceReportSupport.TOP_K);
        root.put("confidence", RagConfidenceReportSupport.confidenceMethod());
        root.put("holdout", RagConfidenceReportSupport.reportMap(holdout));
        root.put("main", RagConfidenceReportSupport.reportMap(main));
        return OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root);
    }

    private static String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

}
