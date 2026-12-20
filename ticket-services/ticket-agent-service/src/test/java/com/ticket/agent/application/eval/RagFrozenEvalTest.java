package com.ticket.agent.application.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.application.eval.RagConfidenceReportSupport.ConfidentReport;
import com.ticket.agent.application.guard.EvidenceGate;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.embedding.LocalHashEmbeddingModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.core.io.ClassPathResource;

import java.io.BufferedReader;
import java.io.InputStreamReader;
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
 * 检索改造前的冻结留出集基线：100 道可答题 + 40 道 hard no-answer。
 * 这组数据在 ES BM25+kNN / cross-encoder 改造前创建并保存基线，后续用同一份数据对照；
 * 按本轮约定它也参与门槛校准，因此只作为内部前后对照集，不再宣称严格盲测。
 */
class RagFrozenEvalTest {

    private static final String FROZEN_DATASET = "eval/rag-holdout-frozen.jsonl";
    private static final String NO_ANSWER_DATASET = "eval/rag-no-answer-hard.jsonl";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    @DisplayName("本地哈希为冻结 100 题与 40 道 hard no-answer 输出基线")
    void localHashFrozenBaseline() throws Exception {
        AgentAiProperties properties = new AgentAiProperties();
        RagEvalFixtures.Assembly assembly = RagEvalFixtures.assemble(
                new LocalHashEmbeddingModel(properties.getEmbedding().getDimensions()), properties);
        run("local-hash", "local-hash", properties.getEmbedding().getDimensions(),
                assembly, properties, Path.of("target", "rag-frozen-eval-local-hash.json"));
    }

    @Test
    @DisplayName("真实 Ollama embedding 为冻结 100 题与 40 道 hard no-answer 输出基线")
    void realEmbeddingFrozenBaseline() throws Exception {
        String apiKey = System.getenv("TICKET_AI_EMBEDDING_API_KEY");
        assumeTrue(apiKey != null && !apiKey.isBlank(),
                "未设置 TICKET_AI_EMBEDDING_API_KEY，跳过真实 embedding 冻结集基线");

        AgentAiProperties properties = new AgentAiProperties();
        EvalModelFixtures.configureEmbeddingProvider(properties);
        EmbeddingModel embedding = new OpenAiEmbeddingModel(OpenAiEmbeddingOptions.builder().
                model(envOrDefault("TICKET_AI_EMBEDDING_MODEL", "qwen3-embedding:0.6b")).
                baseUrl(envOrDefault("TICKET_AI_EMBEDDING_BASE_URL", "http://127.0.0.1:11434/v1")).
                apiKey(apiKey.trim()).
                build());
        RagEvalFixtures.Assembly assembly = RagEvalFixtures.assemble(embedding, properties);
        run(envOrDefault("TICKET_AI_EMBEDDING_PROVIDER", "ollama"),
                envOrDefault("TICKET_AI_EMBEDDING_MODEL", "qwen3-embedding:0.6b"),
                embedding.embed("维度探测").length, assembly, properties,
                Path.of("target", "rag-frozen-eval-openai.json"));
    }

    private void run(String provider, String model, int dimensions, RagEvalFixtures.Assembly assembly,
                     AgentAiProperties properties, Path output) throws Exception {
        RagEvalDataset frozen = new RagEvalDataset(FROZEN_DATASET);
        ConfidentReport frozenReport = RagConfidenceReportSupport.evaluate(frozen, assembly.retriever());
        RagConfidenceReportSupport.assertWellFormed(frozenReport, 100);

        List<NoAnswerCase> noAnswerCases = loadNoAnswerCases();
        EvidenceGate gate = new EvidenceGate(properties);
        NoAnswerReport noAnswerReport = evaluateNoAnswer(noAnswerCases, assembly.retriever(), gate);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("generatedBy", "RagFrozenEvalTest");
        root.put("date", LocalDate.now().toString());
        root.put("provider", provider);
        root.put("model", model);
        root.put("dimensions", dimensions);
        root.put("chunkCount", assembly.knowledgeBase().allChunks().size());
        root.put("k", RagConfidenceReportSupport.K);
        root.put("topK", RagConfidenceReportSupport.TOP_K);
        root.put("confidence", RagConfidenceReportSupport.confidenceMethod());
        root.put("frozen", RagConfidenceReportSupport.reportMap(frozenReport));
        root.put("noAnswer", noAnswerReport.toMap());
        Files.writeString(output, OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root),
                StandardCharsets.UTF_8);
        System.out.printf("[RAG-FROZEN] %s N=%d recall@3=%.4f [%.4f, %.4f] noAnswerBlocked=%d/%d%n",
                output, frozenReport.totalQuestions(), frozenReport.recallAtK(),
                frozenReport.recallInterval().lower(), frozenReport.recallInterval().upper(),
                noAnswerReport.blocked(), noAnswerReport.total());
    }

    private List<NoAnswerCase> loadNoAnswerCases() throws Exception {
        ClassPathResource resource = new ClassPathResource(NO_ANSWER_DATASET);
        List<NoAnswerCase> cases = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                    cases.add(OBJECT_MAPPER.readValue(trimmed, NoAnswerCase.class));
                }
            }
        }
        org.assertj.core.api.Assertions.assertThat(cases).hasSize(40);
        return List.copyOf(cases);
    }

    private NoAnswerReport evaluateNoAnswer(List<NoAnswerCase> cases, HybridRetriever retriever,
                                            EvidenceGate gate) {
        int blocked = 0;
        int retrievedAny = 0;
        Map<String, Integer> byCategory = new LinkedHashMap<>();
        List<String> allowedQuestions = new ArrayList<>();
        for (NoAnswerCase noAnswerCase : cases) {
            var result = retriever.retrieve(noAnswerCase.question(), 3);
            boolean hasHit = !result.knowledgeChunks().isEmpty();
            boolean allowed = gate.evaluate(result).allowed();
            if (hasHit) {
                retrievedAny++;
            }
            if (allowed) {
                allowedQuestions.add(noAnswerCase.question());
            } else {
                blocked++;
            }
            byCategory.merge(noAnswerCase.category(), 1, Integer::sum);
        }
        return new NoAnswerReport(cases.size(), blocked, retrievedAny, allowedQuestions, byCategory);
    }

    private static String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private record NoAnswerCase(String question, String category) {
    }

    private record NoAnswerReport(int total, int blocked, int retrievedAny, List<String> allowedQuestions,
                                  Map<String, Integer> byCategory) {

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("dataset", NO_ANSWER_DATASET);
            map.put("total", total);
            map.put("blocked", blocked);
            map.put("retrievedAny", retrievedAny);
            map.put("allowedQuestions", allowedQuestions);
            map.put("byCategory", byCategory);
            return map;
        }
    }
}
