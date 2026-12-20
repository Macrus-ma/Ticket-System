package com.ticket.agent.application.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.application.guard.EvidenceGate;
import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.domain.model.KnowledgeVersion;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.ElasticsearchKnowledgeStore;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import com.ticket.agent.infrastructure.rag.KnowledgeKeywordSearcher;
import com.ticket.agent.infrastructure.rag.KnowledgeVectorSearcher;
import com.ticket.agent.infrastructure.rag.RagResult;
import com.ticket.agent.infrastructure.rag.rerank.CrossEncoderReranker;
import com.ticket.agent.infrastructure.rag.rerank.OnnxCrossEncoderReranker;
import com.ticket.agent.infrastructure.rag.rerank.OnnxCrossEncoderSettings;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 真实 ES + cjk analyzer + cross-encoder 的 146 题拒答门槛校准。
 * 复用 {@link GuardCalibrationTest} 的题库口径（41 主集 + 5 留出 + 100 冻结可答题，40 道 hard no-answer），
 * 结果写入 target/guard-calibration-es-cjk.json，供应用 yml 门槛调整决策引用；
 * 需要 TICKET_ES_IT=true、真实 embedding 与本地 ONNX cross-encoder 模型。
 */
class GuardCalibrationEsCjkTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    @DisplayName("真实 ES cjk + CE 校准 146 题拒答门槛并输出候选阈值扫描")
    void calibratesThresholdsWithEsCjkAndCrossEncoder() throws Exception {
        assumeTrue("true".equalsIgnoreCase(System.getenv("TICKET_ES_IT")),
                "未设置 TICKET_ES_IT=true，跳过 ES 门槛校准");
        assumeTrue(System.getenv("TICKET_AI_EMBEDDING_API_KEY") != null
                        && !System.getenv("TICKET_AI_EMBEDDING_API_KEY").isBlank(),
                "未设置真实 embedding 环境变量，跳过 ES 门槛校准");

        AgentAiProperties properties = new AgentAiProperties();
        EvalModelFixtures.configureEmbeddingProvider(properties);
        EmbeddingModel embedding = EvalModelFixtures.embeddingFromEnv(properties);
        String provider = EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_PROVIDER", "ollama");
        String model = EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_MODEL", "qwen3-embedding:0.6b");
        int dimensions = embedding.embed("维度探测").length;

        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();
        ElasticsearchKnowledgeStore store = new ElasticsearchKnowledgeStore(esProperties());
        String indexName = "ticket-knowledge-guard-cjk-" + System.currentTimeMillis();
        CrossEncoderReranker crossEncoder = crossEncoder();
        assumeTrue(crossEncoder != null, "未找到本地 cross-encoder 模型，跳过 ES+CE 门槛校准");
        try {
            store.replaceIndex(indexName, dimensions, storedChunks(knowledgeBase, embedding));
            EsSearcher esSearcher = new EsSearcher(store, indexName, embedding,
                    properties.getRag().getSimilarityThreshold());
            HybridRetriever retriever = new HybridRetriever(knowledgeBase, esSearcher, esSearcher, properties,
                    crossEncoder);
            EvidenceGate gate = new EvidenceGate(properties);

            List<RagEvalCase> mainCases = new RagEvalDataset().cases();
            List<RagEvalCase> holdoutCases = new RagEvalDataset("eval/rag-holdout.jsonl").cases();
            List<RagEvalCase> frozenCases = new RagEvalDataset("eval/rag-holdout-frozen.jsonl").cases();
            List<String> noAnswerQuestions = loadNoAnswerQuestions();

            List<Sample> answerableSamples = new ArrayList<>();
            int mainPassed = evaluateCases(mainCases, retriever, gate, answerableSamples);
            int holdoutPassed = evaluateCases(holdoutCases, retriever, gate, answerableSamples);
            int frozenPassed = evaluateCases(frozenCases, retriever, gate, answerableSamples);
            List<Sample> noAnswerSamples = new ArrayList<>();
            for (String question : noAnswerQuestions) {
                RagResult result = retriever.retrieve(question, 3);
                noAnswerSamples.add(sample(question, gate.evaluate(result)));
            }
            int noAnswerBlocked = (int) noAnswerSamples.stream().filter(item -> !item.allowed()).count();
            int answerableTotal = mainCases.size() + holdoutCases.size() + frozenCases.size();
            int misRefused = answerableTotal - mainPassed - holdoutPassed - frozenPassed;

            Map<String, Object> report = new LinkedHashMap<>();
            report.put("generatedBy", "GuardCalibrationEsCjkTest");
            report.put("date", LocalDate.now().toString());
            report.put("retrievalMode", "es-bm25-knn-cross-encoder");
            report.put("analyzer", ElasticsearchKnowledgeStore.ANALYZER_CJK);
            report.put("indexMappingVersion", KnowledgeVersion.INDEX_MAPPING_VERSION);
            report.put("indexName", indexName);
            report.put("esUri", EvalModelFixtures.envOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200"));
            report.put("provider", provider);
            report.put("model", model);
            report.put("dimensions", dimensions);
            report.put("chunkCount", knowledgeBase.allChunks().size());
            report.put("thresholds", thresholds(properties));
            report.put("answerableQuestions", answerableTotal);
            report.put("mainAnswerable", mainCases.size());
            report.put("holdoutQuestions", holdoutCases.size());
            report.put("frozenQuestions", frozenCases.size());
            report.put("mainPassed", mainPassed);
            report.put("holdoutPassed", holdoutPassed);
            report.put("frozenPassed", frozenPassed);
            report.put("misRefused", misRefused);
            report.put("misRefusalRate", round((double) misRefused / answerableTotal));
            report.put("noAnswerQuestions", noAnswerQuestions.size());
            report.put("noAnswerBlocked", noAnswerBlocked);
            report.put("refusalRate", round((double) noAnswerBlocked / noAnswerQuestions.size()));
            report.put("minAnswerableScore", round(min(answerableSamples, Sample::topScore)));
            report.put("minAnswerableCoverage", round(min(answerableSamples, Sample::topCoverage)));
            report.put("minAnswerableVectorSimilarity", round(min(answerableSamples, Sample::topVectorSimilarity)));
            report.put("maxNoAnswerScore", round(max(noAnswerSamples, Sample::topScore)));
            report.put("maxNoAnswerCoverage", round(max(noAnswerSamples, Sample::topCoverage)));
            report.put("maxNoAnswerVectorSimilarity", round(max(noAnswerSamples, Sample::topVectorSimilarity)));
            report.put("blockedAnswerable", samples(answerableSamples.stream().filter(item -> !item.allowed())));
            report.put("passedNoAnswer", samples(noAnswerSamples.stream().filter(Sample::allowed)));
            report.put("noAnswerSignals", samples(noAnswerSamples.stream()));
            report.put("thresholdSweep", thresholdSweep(answerableSamples, noAnswerSamples));
            report.put("environment", evalEnvironment());
            report.put("command", "mvn -o -B -pl ticket-services/ticket-agent-service -am test "
                    + "\"-Dtest=GuardCalibrationEsCjkTest\" \"-Dsurefire.failIfNoSpecifiedTests=false\" "
                    + "(TICKET_ES_IT=true, TICKET_AI_EMBEDDING_API_KEY=<secret>, "
                    + "TICKET_AI_EMBEDDING_BASE_URL=http://127.0.0.1:11434/v1, "
                    + "TICKET_AI_EMBEDDING_MODEL=qwen3-embedding:0.6b)");

            System.out.printf("Guard calibration (ES+cjk+CE): answerable passed %d/%d (main %d/%d, holdout %d/%d,"
                            + " frozen %d/%d), noAnswer blocked %d/%d%n",
                    mainPassed + holdoutPassed + frozenPassed, answerableTotal, mainPassed, mainCases.size(),
                    holdoutPassed, holdoutCases.size(), frozenPassed, frozenCases.size(),
                    noAnswerBlocked, noAnswerQuestions.size());
            Path output = Path.of("target", "guard-calibration-es-cjk.json");
            Files.createDirectories(output.getParent());
            Files.writeString(output, OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(report),
                    StandardCharsets.UTF_8);

            assertThat(mainCases).hasSize(41);
            assertThat(holdoutCases).hasSize(5);
            assertThat(frozenCases).hasSize(100);
            assertThat(noAnswerQuestions).hasSize(40);
        } finally {
            try {
                if (store.isEnabled() && store.indexExists(indexName)) {
                    store.deleteIndex(indexName);
                }
            } finally {
                if (crossEncoder instanceof AutoCloseable closeable) {
                    closeable.close();
                }
                store.close();
            }
        }
    }

    private int evaluateCases(List<RagEvalCase> cases, HybridRetriever retriever, EvidenceGate gate,
                              List<Sample> samples) {
        int passed = 0;
        for (RagEvalCase evalCase : cases) {
            RagResult result = retriever.retrieve(evalCase.question(), 3);
            Sample sample = sample(evalCase.question(), gate.evaluate(result));
            samples.add(sample);
            if (sample.allowed()) {
                passed++;
            }
        }
        return passed;
    }

    private Sample sample(String question, EvidenceGate.GateResult gateResult) {
        return new Sample(question, gateResult.reason(), gateResult.allowed(), gateResult.evidenceCount(),
                gateResult.topScore(), gateResult.topCoverage(), gateResult.topVectorSimilarity());
    }

    private List<Map<String, Object>> samples(java.util.stream.Stream<Sample> stream) {
        return stream.map(this::sampleMap).toList();
    }

    private Map<String, Object> sampleMap(Sample sample) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("question", sample.question());
        item.put("reason", sample.reason());
        item.put("topScore", round(sample.topScore()));
        item.put("topCoverage", round(sample.topCoverage()));
        item.put("topVectorSimilarity", round(sample.topVectorSimilarity()));
        return item;
    }

    private List<Map<String, Object>> thresholdSweep(List<Sample> answerable, List<Sample> noAnswer) {
        double[] scores = {0.25D, 0.28D, 0.30D, 0.32D, 0.34D};
        double[] coverages = {0.036D, 0.05D, 0.10D};
        double[] vectors = {0.47D, 0.50D, 0.60D, 0.65D, 0.70D, 0.75D, 0.76D, 0.80D};
        List<Map<String, Object>> sweep = new ArrayList<>();
        for (double score : scores) {
            for (double coverage : coverages) {
                for (double vector : vectors) {
                    int answerableBlocked = (int) answerable.stream()
                            .filter(item -> !allows(item, score, coverage, vector)).count();
                    int noAnswerBlocked = (int) noAnswer.stream()
                            .filter(item -> !allows(item, score, coverage, vector)).count();
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("minScore", score);
                    item.put("minCoverage", coverage);
                    item.put("minVectorSimilarity", vector);
                    item.put("answerableBlocked", answerableBlocked);
                    item.put("noAnswerBlocked", noAnswerBlocked);
                    sweep.add(item);
                }
            }
        }
        sweep.sort((left, right) -> {
            int byAnswerable = Integer.compare((int) left.get("answerableBlocked"),
                    (int) right.get("answerableBlocked"));
            if (byAnswerable != 0) {
                return byAnswerable;
            }
            return Integer.compare((int) right.get("noAnswerBlocked"), (int) left.get("noAnswerBlocked"));
        });
        return sweep;
    }

    private boolean allows(Sample sample, double minScore, double minCoverage, double minVector) {
        return sample.evidenceCount() >= 1 && sample.topScore() >= minScore
                && sample.topCoverage() >= minCoverage && sample.topVectorSimilarity() >= minVector;
    }

    private double min(List<Sample> samples, java.util.function.ToDoubleFunction<Sample> extractor) {
        return samples.stream().mapToDouble(extractor).min().orElse(0D);
    }

    private double max(List<Sample> samples, java.util.function.ToDoubleFunction<Sample> extractor) {
        return samples.stream().mapToDouble(extractor).max().orElse(0D);
    }

    private List<String> loadNoAnswerQuestions() throws Exception {
        List<String> questions = new ArrayList<>();
        for (String line : new ClassPathResource("eval/rag-no-answer-hard.jsonl").
                getContentAsString(StandardCharsets.UTF_8).lines().filter(item -> !item.isBlank()).toList()) {
            questions.add(OBJECT_MAPPER.readTree(line).get("question").asText());
        }
        return questions;
    }

    private AgentAiProperties esProperties() {
        AgentAiProperties properties = new AgentAiProperties();
        String uris = EvalModelFixtures.envOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200");
        properties.getKnowledge().setElasticsearchUris(Arrays.stream(uris.split(",")).map(String::trim).toList());
        properties.getKnowledge().setElasticsearchTimeoutMs(5000L);
        return properties;
    }

    private CrossEncoderReranker crossEncoder() {
        String dir = System.getProperty("ticket.reranker.model-dir",
                EvalModelFixtures.envOrDefault("TICKET_RERANKER_MODEL_DIR",
                        Path.of(System.getProperty("user.home"), ".ticket-models", "bge-reranker-base").toString()));
        Path modelPath = Path.of(dir, "onnx", "model_quantized.onnx");
        Path tokenizerPath = Path.of(dir, "tokenizer.json");
        if (!Files.isRegularFile(modelPath) || !Files.isRegularFile(tokenizerPath)) {
            return null;
        }
        return new OnnxCrossEncoderReranker(new OnnxCrossEncoderSettings(modelPath, tokenizerPath, 512, 4));
    }

    private List<StoredKnowledgeChunk> storedChunks(KnowledgeBase knowledgeBase, EmbeddingModel embedding) {
        List<KnowledgeChunk> chunks = knowledgeBase.allChunks();
        List<StoredKnowledgeChunk> stored = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            KnowledgeChunk chunk = chunks.get(i);
            stored.add(new StoredKnowledgeChunk((long) i, 1L, 1L, i, chunk.title(), chunk.content(),
                    chunk.keywords(), chunk.source(), "eval-" + i, floats(embedding.embed(chunk.content()))));
        }
        return stored;
    }

    private Map<String, Object> thresholds(AgentAiProperties properties) {
        Map<String, Object> thresholds = new LinkedHashMap<>();
        thresholds.put("minEvidenceCount", properties.getGuard().getMinEvidenceCount());
        thresholds.put("minScore", properties.getGuard().getMinScore());
        thresholds.put("minCoverage", properties.getGuard().getMinCoverage());
        thresholds.put("minVectorSimilarity", properties.getGuard().getMinVectorSimilarity());
        return thresholds;
    }

    private Map<String, Object> evalEnvironment() {
        Map<String, Object> environment = new LinkedHashMap<>();
        environment.put("TICKET_ES_IT", EvalModelFixtures.envOrDefault("TICKET_ES_IT", ""));
        environment.put("ELASTICSEARCH_URIS",
                EvalModelFixtures.envOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200"));
        environment.put("TICKET_AI_EMBEDDING_PROVIDER",
                EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_PROVIDER", ""));
        environment.put("TICKET_AI_EMBEDDING_BASE_URL",
                EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_BASE_URL", ""));
        environment.put("TICKET_AI_EMBEDDING_MODEL",
                EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_MODEL", ""));
        environment.put("TICKET_RERANKER_MODEL_DIR", System.getProperty("ticket.reranker.model-dir",
                EvalModelFixtures.envOrDefault("TICKET_RERANKER_MODEL_DIR", "")));
        return environment;
    }

    private List<Float> floats(float[] vector) {
        List<Float> values = new ArrayList<>(vector.length);
        for (float value : vector) {
            values.add(value);
        }
        return values;
    }

    private double round(double value) {
        return Math.round(value * 10000D) / 10000D;
    }

    private record Sample(String question, String reason, boolean allowed, int evidenceCount,
                          double topScore, double topCoverage, double topVectorSimilarity) {
    }

    private record EsSearcher(ElasticsearchKnowledgeStore store, String index, EmbeddingModel embedding,
                              double minSimilarity) implements KnowledgeVectorSearcher, KnowledgeKeywordSearcher {

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public List<VectorHit> search(String query, int topK) {
            return store.search(index, floats(embedding.embed(query)), topK, minSimilarity);
        }

        @Override
        public List<KnowledgeChunk> searchKeyword(String query, int limit) {
            return store.searchKeyword(index, query, limit);
        }

        private List<Float> floats(float[] vector) {
            List<Float> values = new ArrayList<>(vector.length);
            for (float value : vector) {
                values.add(value);
            }
            return values;
        }
    }
}
