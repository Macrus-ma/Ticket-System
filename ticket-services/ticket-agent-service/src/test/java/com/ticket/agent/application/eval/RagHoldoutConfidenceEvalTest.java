package com.ticket.agent.application.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 100 题独立报告留出集的检索评估：旧 5 题只作为阈值校准集，不再用它报 Recall 点估计；
 * 本测试输出 Recall@3、MRR、HitRate@3、FullRecall@3 的 95% 置信区间（二值用 Wilson、均值用 bootstrap），
 * 并保存可审计 JSON 供文档引用。留出集不参与阈值/检索参数调优。
 */
class RagHoldoutConfidenceEvalTest {

    private static final String HOLDOUT_DATASET = "eval/rag-holdout-eval.jsonl";
    private static final String MAIN_DATASET = "eval/rag-qa.jsonl";
    private static final int K = 3;
    private static final int TOP_K = 3;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    @DisplayName("本地哈希为 100 题留出集输出点估计与 95% 置信区间")
    void localHashHoldoutReportsConfidence() throws Exception {
        AgentAiProperties properties = new AgentAiProperties();
        RagEvalFixtures.Assembly assembly = RagEvalFixtures.assemble(
                new LocalHashEmbeddingModel(properties.getEmbedding().getDimensions()), properties);
        ConfidentReport holdout = evaluate(new RagEvalDataset(HOLDOUT_DATASET), assembly.retriever());
        ConfidentReport main = evaluate(new RagEvalDataset(MAIN_DATASET), assembly.retriever());

        Path output = Path.of("target", "rag-holdout-eval-local-hash.json");
        Files.writeString(output, renderJson("local-hash", "local-hash", properties.getEmbedding().getDimensions(),
                assembly.knowledgeBase().allChunks().size(), holdout, main), StandardCharsets.UTF_8);

        assertThatConfidenceIsWellFormed(holdout);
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
        ConfidentReport holdout = evaluate(new RagEvalDataset(HOLDOUT_DATASET), assembly.retriever());
        ConfidentReport main = evaluate(new RagEvalDataset(MAIN_DATASET), assembly.retriever());

        int dimensions = embedding.embed("维度探测").length;
        Path output = Path.of("target", "rag-holdout-eval-openai.json");
        Files.writeString(output, renderJson(
                envOrDefault("TICKET_AI_EMBEDDING_PROVIDER", "ollama"),
                envOrDefault("TICKET_AI_EMBEDDING_MODEL", "qwen3-embedding:0.6b"),
                dimensions, assembly.knowledgeBase().allChunks().size(), holdout, main), StandardCharsets.UTF_8);

        assertThatConfidenceIsWellFormed(holdout);
        System.out.printf("[RAG-HOLDOUT] N=%d recall@3=%.4f [%.4f, %.4f] hitRate@3=%.4f [%.4f, %.4f] mrr=%.4f [%.4f, %.4f]%n",
                holdout.totalQuestions(), holdout.recallAtK(), holdout.recallInterval().lower(),
                holdout.recallInterval().upper(), holdout.hitRateAtK(), holdout.hitInterval().lower(),
                holdout.hitInterval().upper(), holdout.mrr(), holdout.mrrInterval().lower(),
                holdout.mrrInterval().upper());
    }

    private ConfidentReport evaluate(RagEvalDataset dataset, HybridRetriever retriever) {
        RagEvaluator evaluator = new RagEvaluator(dataset, retriever);
        EvalReport report = evaluator.evaluate(K, TOP_K);
        List<RagEvaluator.CaseScore> scores = evaluator.scoreCases(K, TOP_K);
        List<Double> recalls = scores.stream().map(RagEvaluator.CaseScore::recallAtK).toList();
        List<Double> mrrs = scores.stream().map(RagEvaluator.CaseScore::reciprocalRank).toList();
        int hits = (int) scores.stream().filter(RagEvaluator.CaseScore::hitAtK).count();
        int fullRecalls = (int) scores.stream().filter(score -> score.recallAtK() >= 1D).count();
        RetrievalConfidence.Interval recallInterval = RetrievalConfidence.bootstrapMean(recalls);
        RetrievalConfidence.Interval mrrInterval = RetrievalConfidence.bootstrapMean(mrrs);
        RetrievalConfidence.Interval hitInterval = RetrievalConfidence.wilson(hits, scores.size());
        RetrievalConfidence.Interval fullInterval = RetrievalConfidence.wilson(fullRecalls, scores.size());
        return new ConfidentReport(dataset.resourcePath(), scores.size(), report.recallAtK(), recallInterval,
                report.mrr(), mrrInterval, report.hitRate(), hitInterval,
                (double) fullRecalls / Math.max(1, scores.size()), fullInterval,
                report.failures().size(), scores.stream()
                .filter(score -> score.recallAtK() < 1D)
                .map(score -> score.evalCase().question()).toList());
    }

    private void assertThatConfidenceIsWellFormed(ConfidentReport report) {
        org.assertj.core.api.Assertions.assertThat(report.totalQuestions())
                .as("独立留出集应达到 100 题").isGreaterThanOrEqualTo(100);
        org.assertj.core.api.Assertions.assertThat(report.recallAtK())
                .isBetween(report.recallInterval().lower(), report.recallInterval().upper());
        org.assertj.core.api.Assertions.assertThat(report.hitRateAtK())
                .isBetween(report.hitInterval().lower(), report.hitInterval().upper());
        org.assertj.core.api.Assertions.assertThat(report.recallInterval().lower())
                .isLessThanOrEqualTo(report.recallInterval().upper());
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
        root.put("k", K);
        root.put("topK", TOP_K);
        Map<String, Object> confidence = new LinkedHashMap<>();
        confidence.put("binaryMetric", "Wilson score interval, 95%");
        confidence.put("meanMetric", "bootstrap percentile interval, 95%, 10000 resamples, fixed seed 20261220");
        root.put("confidence", confidence);
        root.put("holdout", reportMap(holdout));
        root.put("main", reportMap(main));
        return OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root);
    }

    private Map<String, Object> reportMap(ConfidentReport report) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("dataset", report.dataset());
        map.put("totalQuestions", report.totalQuestions());
        map.put("recallAtK", report.recallAtK());
        map.put("recallAtK95CI", intervalMap(report.recallInterval()));
        map.put("mrr", report.mrr());
        map.put("mrr95CI", intervalMap(report.mrrInterval()));
        map.put("hitRateAtK", report.hitRateAtK());
        map.put("hitRateAtK95CI", intervalMap(report.hitInterval()));
        map.put("fullRecallRateAtK", report.fullRecallRateAtK());
        map.put("fullRecallRateAtK95CI", intervalMap(report.fullInterval()));
        map.put("missCount", report.missCount());
        map.put("missQuestions", report.missQuestions());
        return map;
    }

    private Map<String, Object> intervalMap(RetrievalConfidence.Interval interval) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("lower", interval.lower());
        map.put("upper", interval.upper());
        return map;
    }

    private static String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private record ConfidentReport(
            String dataset,
            int totalQuestions,
            double recallAtK,
            RetrievalConfidence.Interval recallInterval,
            double mrr,
            RetrievalConfidence.Interval mrrInterval,
            double hitRateAtK,
            RetrievalConfidence.Interval hitInterval,
            double fullRecallRateAtK,
            RetrievalConfidence.Interval fullInterval,
            int missCount,
            List<String> missQuestions
    ) {
    }
}
