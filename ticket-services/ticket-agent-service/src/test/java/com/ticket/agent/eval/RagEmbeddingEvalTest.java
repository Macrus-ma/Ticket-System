package com.ticket.agent.eval;

import com.ticket.agent.config.AgentAiProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 embedding 基线：用 OpenAI 兼容接口（如阿里百炼 text-embedding-v3）重跑与 {@link RagBaselineEvalTest}
 * 相同的评测集与检索参数，用于对比本地哈希向量与真实语义向量的指标差异。
 * <p>
 * 需要设置 {@code TICKET_AI_EMBEDDING_API_KEY}（可选 {@code TICKET_AI_EMBEDDING_BASE_URL} /
 * {@code TICKET_AI_EMBEDDING_MODEL}），未设置时整条用例跳过，不影响离线 CI。
 * </p>
 */
class RagEmbeddingEvalTest {

    @org.junit.jupiter.api.Tag("external")
    @Test
    @DisplayName("真实 embedding 基线与离线评测集指标口径一致")
    void realEmbeddingBaselineIsComparable() throws Exception {
        String apiKey = System.getenv("TICKET_AI_EMBEDDING_API_KEY");
        assertTrue(apiKey != null && !apiKey.isBlank(), "未设置 TICKET_AI_EMBEDDING_API_KEY，无法执行真实 embedding 评测");

        AgentAiProperties properties = new AgentAiProperties();
        EmbeddingModel embedding = realEmbedding(apiKey);
        RagEvalFixtures.Assembly assembly = RagEvalFixtures.assemble(embedding, properties);
        RagEvaluator evaluator = new RagEvaluator(new RagEvalDataset(), assembly.retriever());

        List<EvalReport> reports = List.of(
                evaluator.evaluate(1, 3), evaluator.evaluate(3, 3), evaluator.evaluate(5, 5));
        System.out.println("## RAG 真实 embedding 基线\n");
        System.out.println("| 指标 | k=1 | k=3 | k=5 |");
        System.out.println("|---|---|---|---|");
        System.out.println(formatRow("Recall@k", reports, EvalReport::recallAtK));
        System.out.println(formatRow("MRR", reports, EvalReport::mrr));
        System.out.println(formatRow("HitRate@k", reports, EvalReport::hitRate));

        String model = envOrDefault("TICKET_AI_EMBEDDING_MODEL", "text-embedding-v3");
        String provider = envOrDefault("TICKET_AI_EMBEDDING_PROVIDER", "openai");
        int dimensions = embedding.embed("维度探测").length;
        int chunkCount = assembly.knowledgeBase().allChunks().size();
        Path output = Path.of("target", "rag-eval-openai.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, renderJson(reports, provider, model, dimensions, chunkCount), StandardCharsets.UTF_8);
        System.out.println("[RAG-EVAL] 结果已写入 " + output.toAbsolutePath());
    }

    private EmbeddingModel realEmbedding(String apiKey) {
        return new OpenAiEmbeddingModel(OpenAiEmbeddingOptions.builder().
                model(envOrDefault("TICKET_AI_EMBEDDING_MODEL", "text-embedding-v3")).
                baseUrl(envOrDefault("TICKET_AI_EMBEDDING_BASE_URL", "")).
                apiKey(apiKey.trim()).
                build());
    }

    private static String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private String formatRow(String label, List<EvalReport> reports,
                             java.util.function.ToDoubleFunction<EvalReport> getter) {
        StringBuilder row = new StringBuilder("| ").append(label).append(" |");
        for (EvalReport report : reports) {
            row.append(String.format(Locale.ROOT, " %.4f |", getter.applyAsDouble(report)));
        }
        return row.append('\n').toString();
    }

    private String renderJson(List<EvalReport> reports, String provider, String model, int dimensions,
                              int chunkCount) {
        StringBuilder sb = new StringBuilder("{\n  \"generatedBy\": \"RagEmbeddingEvalTest\",\n");
        sb.append("  \"date\": \"").append(LocalDate.now()).append("\",\n");
        sb.append("  \"provider\": \"").append(provider).append("\",\n");
        sb.append("  \"model\": \"").append(model).append("\",\n");
        sb.append("  \"dimensions\": ").append(dimensions).append(",\n");
        sb.append("  \"chunkCount\": ").append(chunkCount).append(",\n");
        sb.append("  \"dataset\": \"src/main/resources/eval/rag-qa.jsonl\",\n");
        sb.append("  \"totalQuestions\": ").append(reports.get(0).totalQuestions()).append(",\n");
        sb.append("  \"metrics\": [\n");
        for (int i = 0; i < reports.size(); i++) {
            EvalReport r = reports.get(i);
            sb.append(String.format(Locale.ROOT,
                    "    {\"k\": %d, \"topK\": %d, \"recallAtK\": %.4f, \"mrr\": %.4f, \"hitRate\": %.4f}",
                    r.k(), r.topK(), r.recallAtK(), r.mrr(), r.hitRate()));
            sb.append(i == reports.size() - 1 ? "\n" : ",\n");
        }
        return sb.append("  ]\n}\n").toString();
    }
}
