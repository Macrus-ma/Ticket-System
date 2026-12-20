package com.ticket.agent.application.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.application.eval.RagConfidenceReportSupport.ConfidentReport;
import com.ticket.agent.application.guard.EvidenceGate;
import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.domain.model.KnowledgeVersion;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.ElasticsearchKnowledgeStore;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import com.ticket.agent.infrastructure.rag.KnowledgeKeywordSearcher;
import com.ticket.agent.infrastructure.rag.KnowledgeVectorIndex;
import com.ticket.agent.infrastructure.rag.KnowledgeVectorSearcher;
import com.ticket.agent.infrastructure.rag.RagResult;
import com.ticket.agent.infrastructure.rag.rerank.CrossEncoderReranker;
import com.ticket.agent.infrastructure.rag.rerank.OnnxCrossEncoderReranker;
import com.ticket.agent.infrastructure.rag.rerank.OnnxCrossEncoderSettings;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.ClassPathResource;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 检索改造对照：内存 BM25+kNN / 内存+CE / ES BM25+kNN / ES BM25+kNN+CE。
 * 需要真实 ES（TICKET_ES_IT=true），embedding 按环境变量选择 Ollama 或本地哈希；
 * 只有存在本地 ONNX reranker 模型时才跑带 CE 的两条链路。测试临时索引在 finally 删除。
 */
class RagModesEvalTest {

    private static final String MAIN_DATASET = "eval/rag-qa.jsonl";
    private static final String OLD_HOLDOUT_DATASET = "eval/rag-holdout.jsonl";
    private static final String FROZEN_DATASET = "eval/rag-holdout-frozen.jsonl";
    private static final String NO_ANSWER_DATASET = "eval/rag-no-answer-hard.jsonl";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    @DisplayName("对照内存与 ES BM25+kNN 及 cross-encoder 的检索与门槛指标")
    void comparesRetrievalModes() throws Exception {
        assumeTrue("true".equalsIgnoreCase(System.getenv("TICKET_ES_IT")),
                "未设置 TICKET_ES_IT=true，跳过 ES 检索模式对照");

        AgentAiProperties properties = new AgentAiProperties();
        EvalModelFixtures.configureEmbeddingProvider(properties);
        // 基础链路固定为启发式重排；带 CE 的链路在下方显式注入 CrossEncoderReranker
        properties.getRag().getCrossEncoder().setEnabled(false);
        EmbeddingModel embedding = EvalModelFixtures.embeddingFromEnv(properties);
        boolean realEmbedding = System.getenv("TICKET_AI_EMBEDDING_BASE_URL") != null
                && !System.getenv("TICKET_AI_EMBEDDING_BASE_URL").isBlank();
        String provider = EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_PROVIDER",
                realEmbedding ? "ollama" : "local");
        String model = EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_MODEL",
                realEmbedding ? "qwen3-embedding:0.6b" : "local-hash");
        int dimensions = embedding.embed("维度探测").length;

        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();
        ElasticsearchKnowledgeStore store = new ElasticsearchKnowledgeStore(esProperties());
        String indexName = "ticket-knowledge-modes-" + System.currentTimeMillis();
        CrossEncoderReranker crossEncoder = crossEncoder();
        try {
            List<StoredKnowledgeChunk> stored = storedChunks(knowledgeBase, embedding);
            store.replaceIndex(indexName, dimensions, stored);
            EsSearcher esSearcher = new EsSearcher(store, indexName, embedding,
                    properties.getRag().getSimilarityThreshold());
            KnowledgeVectorIndex memoryIndex = new KnowledgeVectorIndex(knowledgeBase,
                    SimpleVectorStore.builder(embedding).build(), properties);
            memoryIndex.buildIndex();

            HybridRetriever memory = new HybridRetriever(knowledgeBase, memoryIndex, properties);
            HybridRetriever es = new HybridRetriever(knowledgeBase, esSearcher, esSearcher, properties);
            Map<String, HybridRetriever> pipelines = new LinkedHashMap<>();
            pipelines.put("memory", new CachingRetriever(knowledgeBase, memoryIndex, properties, memory));
            pipelines.put("es-bm25-knn", new CachingRetriever(knowledgeBase, memoryIndex, properties, es));
            if (crossEncoder != null) {
                HybridRetriever memoryCe = new HybridRetriever(knowledgeBase,
                        (query, limit) -> knowledgeBase.retrieve(query, limit), memoryIndex, properties, crossEncoder);
                HybridRetriever esCe = new HybridRetriever(knowledgeBase, esSearcher, esSearcher, properties,
                        crossEncoder);
                pipelines.put("memory-cross-encoder",
                        new CachingRetriever(knowledgeBase, memoryIndex, properties, memoryCe));
                pipelines.put("es-bm25-knn-cross-encoder",
                        new CachingRetriever(knowledgeBase, memoryIndex, properties, esCe));
            }

            RagEvalDataset main = new RagEvalDataset(MAIN_DATASET);
            RagEvalDataset old = new RagEvalDataset(OLD_HOLDOUT_DATASET);
            RagEvalDataset frozen = new RagEvalDataset(FROZEN_DATASET);
            List<NoAnswerCase> noAnswer = loadNoAnswerCases();

            Map<String, Object> root = new LinkedHashMap<>();
            root.put("generatedBy", "RagModesEvalTest");
            root.put("date", LocalDate.now().toString());
            root.put("provider", provider);
            root.put("model", model);
            root.put("dimensions", dimensions);
            root.put("chunkCount", knowledgeBase.allChunks().size());
            root.put("crossEncoderEnabled", crossEncoder != null);
            root.put("analyzer", ElasticsearchKnowledgeStore.ANALYZER_CJK);
            root.put("indexMappingVersion", KnowledgeVersion.INDEX_MAPPING_VERSION);
            root.put("keywordSearchFields", List.of("title^2", "content"));
            root.put("indexName", indexName);
            root.put("esUri", EvalModelFixtures.envOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200"));
            root.put("environment", evalEnvironment());
            root.put("ragConfig", ragConfig(properties));
            root.put("guardThresholds", guardThresholds(properties));
            root.put("command", "mvn -o -B -pl ticket-services/ticket-agent-service -am test "
                    + "\"-Dtest=RagModesEvalTest\" \"-Dsurefire.failIfNoSpecifiedTests=false\" "
                    + "(TICKET_ES_IT=true, TICKET_AI_EMBEDDING_API_KEY=<secret>, "
                    + "TICKET_AI_EMBEDDING_BASE_URL=http://127.0.0.1:11434/v1, "
                    + "TICKET_AI_EMBEDDING_MODEL=qwen3-embedding:0.6b)");
            Map<String, Object> pipelineReports = new LinkedHashMap<>();
            for (Map.Entry<String, HybridRetriever> entry : pipelines.entrySet()) {
                pipelineReports.put(entry.getKey(), evaluatePipeline(
                        entry.getValue(), properties, main, old, frozen, noAnswer));
            }
            root.put("pipelines", pipelineReports);
            Path output = Path.of("target", "rag-modes-" + (realEmbedding ? "openai" : "local-hash") + ".json");
            Files.writeString(output, OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root),
                    StandardCharsets.UTF_8);
            System.out.printf("[RAG-MODES] 结果已写入 %s，pipelines=%s%n", output.toAbsolutePath(), pipelines.keySet());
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

    private Map<String, Object> evaluatePipeline(HybridRetriever retriever, AgentAiProperties properties,
                                                 RagEvalDataset main, RagEvalDataset old,
                                                 RagEvalDataset frozen, List<NoAnswerCase> noAnswer) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("main", reportMap(RagConfidenceReportSupport.evaluate(main, retriever)));
        report.put("oldHoldout", reportMap(RagConfidenceReportSupport.evaluate(old, retriever)));
        report.put("frozen", reportMap(RagConfidenceReportSupport.evaluate(frozen, retriever)));
        report.put("gate", evaluateGate(retriever, new EvidenceGate(properties), main, old, frozen, noAnswer));
        return report;
    }

    private Map<String, Object> reportMap(ConfidentReport report) {
        return RagConfidenceReportSupport.reportMap(report);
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

    private Map<String, Object> ragConfig(AgentAiProperties properties) {
        AgentAiProperties.RagSpec rag = properties.getRag();
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("version", rag.getVersion());
        config.put("topK", rag.getTopK());
        config.put("candidateMultiplier", rag.getCandidateMultiplier());
        config.put("rrfK", rag.getRrfK());
        config.put("rerank", rag.isRerank());
        config.put("similarityThreshold", rag.getSimilarityThreshold());
        config.put("coverageWeight", rag.getCoverageWeight());
        config.put("titleWeight", rag.getTitleWeight());
        config.put("vectorWeight", rag.getVectorWeight());
        config.put("crossEncoderMaxCandidates", rag.getCrossEncoder().getMaxCandidates());
        return config;
    }

    private Map<String, Object> guardThresholds(AgentAiProperties properties) {
        AgentAiProperties.GuardSpec guard = properties.getGuard();
        Map<String, Object> thresholds = new LinkedHashMap<>();
        thresholds.put("minEvidenceCount", guard.getMinEvidenceCount());
        thresholds.put("minScore", guard.getMinScore());
        thresholds.put("minCoverage", guard.getMinCoverage());
        thresholds.put("minVectorSimilarity", guard.getMinVectorSimilarity());
        return thresholds;
    }

    private Map<String, Object> evaluateGate(HybridRetriever retriever, EvidenceGate gate, RagEvalDataset main,
                                             RagEvalDataset old, RagEvalDataset frozen,
                                             List<NoAnswerCase> noAnswer) {
        List<RagEvalCase> answerable = new ArrayList<>();
        answerable.addAll(main.cases());
        answerable.addAll(old.cases());
        answerable.addAll(frozen.cases());
        int answerableBlocked = 0;
        List<Map<String, Object>> answerableSamples = new ArrayList<>();
        double minScore = Double.MAX_VALUE;
        double minCoverage = Double.MAX_VALUE;
        double minVector = Double.MAX_VALUE;
        for (RagEvalCase evalCase : answerable) {
            var result = retriever.retrieve(evalCase.question(), 3);
            EvidenceGate.GateResult gateResult = gate.evaluate(result);
            minScore = Math.min(minScore, gateResult.topScore());
            minCoverage = Math.min(minCoverage, gateResult.topCoverage());
            minVector = Math.min(minVector, gateResult.topVectorSimilarity());
            answerableSamples.add(gateSample(evalCase.question(), gateResult));
            if (!gateResult.allowed()) {
                answerableBlocked++;
            }
        }
        int noAnswerBlocked = 0;
        int noAnswerAllowed = 0;
        double maxScore = 0D;
        double maxCoverage = 0D;
        double maxVector = 0D;
        List<String> allowedNoAnswer = new ArrayList<>();
        List<Map<String, Object>> noAnswerSamples = new ArrayList<>();
        for (NoAnswerCase noAnswerCase : noAnswer) {
            var result = retriever.retrieve(noAnswerCase.question(), 3);
            EvidenceGate.GateResult gateResult = gate.evaluate(result);
            maxScore = Math.max(maxScore, gateResult.topScore());
            maxCoverage = Math.max(maxCoverage, gateResult.topCoverage());
            maxVector = Math.max(maxVector, gateResult.topVectorSimilarity());
            noAnswerSamples.add(gateSample(noAnswerCase.question(), gateResult));
            if (gateResult.allowed()) {
                noAnswerAllowed++;
                allowedNoAnswer.add(noAnswerCase.question());
            } else {
                noAnswerBlocked++;
            }
        }
        Map<String, Object> gateReport = new LinkedHashMap<>();
        gateReport.put("answerableTotal", answerable.size());
        gateReport.put("answerableBlocked", answerableBlocked);
        gateReport.put("noAnswerTotal", noAnswer.size());
        gateReport.put("noAnswerBlocked", noAnswerBlocked);
        gateReport.put("noAnswerAllowed", noAnswerAllowed);
        gateReport.put("allowedNoAnswerQuestions", allowedNoAnswer);
        gateReport.put("minAnswerableScore", round(minScore));
        gateReport.put("minAnswerableCoverage", round(minCoverage));
        gateReport.put("minAnswerableVector", round(minVector));
        gateReport.put("maxNoAnswerScore", round(maxScore));
        gateReport.put("maxNoAnswerCoverage", round(maxCoverage));
        gateReport.put("maxNoAnswerVector", round(maxVector));
        gateReport.put("answerableSamples", answerableSamples);
        gateReport.put("noAnswerSamples", noAnswerSamples);
        return gateReport;
    }

    private Map<String, Object> gateSample(String question, EvidenceGate.GateResult gateResult) {
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("question", question);
        sample.put("topScore", round(gateResult.topScore()));
        sample.put("topCoverage", round(gateResult.topCoverage()));
        sample.put("topVectorSimilarity", round(gateResult.topVectorSimilarity()));
        return sample;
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
        return List.copyOf(cases);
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

    private record NoAnswerCase(String question, String category) {
    }

    /**
     * 同一题的检索结果在指标与门槛统计间复用，避免 cross-encoder 对同一查询重复推理。
     * 仅用于评测：实际检索完全委托 delegate。
     */
    private static final class CachingRetriever extends HybridRetriever {

        private final HybridRetriever delegate;

        private final Map<String, RagResult> cache = new ConcurrentHashMap<>();

        private CachingRetriever(KnowledgeBase knowledgeBase, KnowledgeVectorSearcher vectorIndex,
                                 AgentAiProperties properties, HybridRetriever delegate) {
            super(knowledgeBase, vectorIndex, properties);
            this.delegate = delegate;
        }

        @Override
        public RagResult retrieve(String query, int topKOverride) {
            return cache.computeIfAbsent(query + "\u0000" + topKOverride,
                    key -> delegate.retrieve(query, topKOverride));
        }

        @Override
        public RagResult retrieve(String query) {
            return delegate.retrieve(query);
        }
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
