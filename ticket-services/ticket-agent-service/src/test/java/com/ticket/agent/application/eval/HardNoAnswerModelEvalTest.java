package com.ticket.agent.application.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.application.AiRoundRecorder;
import com.ticket.agent.application.guard.AnswerJudgeService;
import com.ticket.agent.application.guard.EvidenceGate;
import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.domain.model.KnowledgeVersion;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.infrastructure.ai.AiModelRegistry;
import com.ticket.agent.infrastructure.ai.AiToolRoundAdvisor;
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
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.ClassPathResource;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 两条真实检索链路（内存 BM25+kNN+ONNX CE / ES BM25+kNN+ONNX CE）的 hard no-answer 端到端评测：
 * 41 道可答题 + 40 道 hard no-answer 题，完整走检索门槛 → 生成 → 模型裁判 → 三分类。
 * <p>
 * 需要显式设置 {@code TICKET_AI_EVAL=true}、{@code AI_API_KEY}、真实 embedding 环境
 * （Ollama，{@code TICKET_AI_EMBEDDING_*}）、{@code TICKET_ES_IT=true} 与本地 ONNX cross-encoder 模型；
 * 任一不可用时通过 JUnit assumption 跳过并说明原因，不伪造结果。
 * 默认只写 {@code target/hard-no-answer-e2e-2026-12-20.json}（可重复覆盖）；传入
 * {@code -Dticket.eval.archive=true} 时才归档到 {@code docs/eval/} 并覆盖已提交报告。
 * 密钥只从环境变量读取，不打印、不落盘。
 */
class HardNoAnswerModelEvalTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final String HARD_NO_ANSWER_DATASET = "eval/rag-no-answer-hard.jsonl";

    private static final String OUTPUT_FILE = "hard-no-answer-e2e-2026-12-20.json";

    private static final int EXPECTED_ANSWERABLE = 41;

    private static final int EXPECTED_NO_ANSWER = 40;

    private static final int TOP_K = 3;

    @Test
    @DisplayName("两条检索链路端到端 hard no-answer 评测：41 可答题 + 40 硬拒答题，含真实 CE 与模型裁判")
    void evaluatesHardNoAnswerEndToEnd() throws Exception {
        String apiKey = EvalModelFixtures.envOrDefault("TICKET_AI_EVAL_API_KEY",
                EvalModelFixtures.envOrDefault("AI_API_KEY", ""));
        assumeTrue("true".equalsIgnoreCase(EvalModelFixtures.envOrDefault("TICKET_AI_EVAL", "false"))
                        && !apiKey.isBlank(),
                "未开启 TICKET_AI_EVAL 或未配置 AI_API_KEY，跳过 hard no-answer 端到端评测");
        assumeTrue(!EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_BASE_URL", "").isBlank(),
                "未配置 TICKET_AI_EMBEDDING_BASE_URL，跳过 hard no-answer 端到端评测（需要真实 Ollama embedding）");
        assumeTrue("true".equalsIgnoreCase(EvalModelFixtures.envOrDefault("TICKET_ES_IT", "false")),
                "未设置 TICKET_ES_IT=true，跳过 hard no-answer 端到端评测（需要真实 ES）");

        Path rerankerDir = rerankerDirectory();
        Path rerankerModelPath = rerankerDir.resolve("onnx").resolve("model_quantized.onnx");
        Path rerankerTokenizerPath = rerankerDir.resolve("tokenizer.json");
        assumeTrue(Files.isRegularFile(rerankerModelPath) && Files.isRegularFile(rerankerTokenizerPath),
                "未找到本地 ONNX cross-encoder 模型（目录 " + rerankerDir + "），跳过 hard no-answer 端到端评测");
        String rerankerSha256 = sha256(rerankerModelPath);

        AgentAiProperties properties = new AgentAiProperties();
        EvalModelFixtures.configureEmbeddingProvider(properties);
        // 两条链路都显式注入同一个真实 ONNX CE；关闭配置开关只为避免 HybridRetriever 内部再加载一份。
        properties.getRag().getCrossEncoder().setEnabled(false);
        String judgeModel = EvalModelFixtures.envOrDefault("ANSWER_JUDGE_MODEL", "");
        properties.getGuard().setJudgeModel(judgeModel);

        String answerModel = EvalModelFixtures.envOrDefault("AI_MODEL", "deepseek-chat");
        AgentAiProperties modelProperties = new AgentAiProperties();
        AgentAiProperties.ModelSpec spec = new AgentAiProperties.ModelSpec();
        spec.setId(answerModel);
        spec.setModel(answerModel);
        spec.setBaseUrl(EvalModelFixtures.envOrDefault("AI_BASE_URL", "https://api.deepseek.com"));
        spec.setApiKey(apiKey);
        spec.setTemperature(Double.parseDouble(
                EvalModelFixtures.envOrDefault("TICKET_AI_EVAL_TEMPERATURE", "0.0")));
        modelProperties.setDefaultModel(answerModel);
        modelProperties.setModels(List.of(spec));

        EmbeddingModel embedding = EvalModelFixtures.embeddingFromEnv(properties);
        String embeddingProvider = properties.getEmbedding().getProvider();
        String embeddingModel = EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_MODEL", "qwen3-embedding:0.6b");
        int dimensions = embedding.embed("维度探测").length;

        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();
        List<RagEvalCase> mainCases = new RagEvalDataset().cases();
        List<HardNoAnswerCase> hardCases = loadHardCases();
        assertThat(mainCases).as("主评测集可答题数量").hasSize(EXPECTED_ANSWERABLE);
        assertThat(hardCases).as("hard no-answer 题数量").hasSize(EXPECTED_NO_ANSWER);
        List<String> hardQuestions = hardCases.stream().map(HardNoAnswerCase::question).toList();
        String esUri = EvalModelFixtures.envOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200");

        ElasticsearchKnowledgeStore store = new ElasticsearchKnowledgeStore(esProperties());
        CrossEncoderReranker crossEncoder = null;
        ExecutorService judgeExecutor = Executors.newVirtualThreadPerTaskExecutor();
        String indexName = "ticket-knowledge-hard-noanswer-" + System.currentTimeMillis();
        try {
            boolean esReachable = esReachable(store, esUri);
            assumeTrue(esReachable, "ES 不可达（" + esUri + "），跳过 hard no-answer 端到端评测");

            crossEncoder = new OnnxCrossEncoderReranker(
                    new OnnxCrossEncoderSettings(rerankerModelPath, rerankerTokenizerPath, 512, 4));
            // 确认 CE 真实可推理；失败直接让测试失败，不静默退回启发式重排。
            assertThat(crossEncoder.scoreBatch("退票", List.of("退票规则"))).as("真实 CE 推理冒烟")
                    .hasSize(1);

            List<StoredKnowledgeChunk> stored = storedChunks(knowledgeBase, embedding);
            store.replaceIndex(indexName, dimensions, stored);
            KnowledgeVectorIndex memoryIndex = new KnowledgeVectorIndex(knowledgeBase,
                    SimpleVectorStore.builder(embedding).build(), properties);
            memoryIndex.buildIndex();
            EsSearcher esSearcher = new EsSearcher(store, indexName, embedding,
                    properties.getRag().getSimilarityThreshold());

            AiModelRegistry registry = new AiModelRegistry(modelProperties,
                    DefaultToolCallingManager.builder().build(),
                    new AiToolRoundAdvisor(new AiRoundRecorder(null)));
            AnswerJudgeService judgeService = new AnswerJudgeService(registry, properties, judgeExecutor);
            EvidenceGate gate = new EvidenceGate(properties);

            Map<String, CachingRetriever> pipelines = new LinkedHashMap<>();
            HybridRetriever memoryRetriever = new HybridRetriever(knowledgeBase,
                    (query, limit) -> knowledgeBase.retrieve(query, limit), memoryIndex, properties, crossEncoder);
            HybridRetriever esRetriever = new HybridRetriever(knowledgeBase, esSearcher, esSearcher,
                    properties, crossEncoder);
            pipelines.put("memory-cross-encoder",
                    new CachingRetriever(knowledgeBase, memoryIndex, properties, memoryRetriever));
            pipelines.put("es-bm25-knn-cross-encoder",
                    new CachingRetriever(knowledgeBase, esSearcher, properties, esRetriever));

            Map<String, Object> pipelineReports = new LinkedHashMap<>();
            for (Map.Entry<String, CachingRetriever> entry : pipelines.entrySet()) {
                CachingRetriever retriever = entry.getValue();
                AnswerQualityEvaluator evaluator = new AnswerQualityEvaluator(retriever, knowledgeBase, registry,
                        gate, judgeService, properties);
                AnswerQualityReport report = evaluator.evaluate(mainCases, hardQuestions);
                assertThat(report.answerableQuestions()).as(entry.getKey() + " 可答题数量")
                        .isEqualTo(EXPECTED_ANSWERABLE);
                assertThat(report.noAnswerQuestions()).as(entry.getKey() + " 无答案题数量")
                        .isEqualTo(EXPECTED_NO_ANSWER);
                pipelineReports.put(entry.getKey(), pipelineReport(report, retriever, gate, mainCases, hardCases));
            }

            Map<String, Object> root = new LinkedHashMap<>();
            root.put("generatedBy", "HardNoAnswerModelEvalTest");
            root.put("date", LocalDate.now().toString());
            root.put("answerModel", answerModel);
            root.put("judgeModel", judgeModel.isBlank() ? answerModel : judgeModel);
            Map<String, Object> embeddingInfo = new LinkedHashMap<>();
            embeddingInfo.put("provider", embeddingProvider);
            embeddingInfo.put("model", embeddingModel);
            embeddingInfo.put("dimensions", dimensions);
            root.put("embedding", embeddingInfo);
            root.put("embeddingProvider", embeddingProvider);
            root.put("embeddingModel", embeddingModel);
            root.put("embeddingDimensions", dimensions);
            root.put("chunkCount", knowledgeBase.allChunks().size());
            root.put("rerankerModelPath", rerankerModelPath.toString());
            root.put("rerankerTokenizerPath", rerankerTokenizerPath.toString());
            root.put("rerankerModelSha256", rerankerSha256);
            root.put("crossEncoderEnabled", true);
            root.put("crossEncoderInjection", "explicit-onnx-shared-by-both-pipelines");
            root.put("indexName", indexName);
            root.put("analyzer", ElasticsearchKnowledgeStore.ANALYZER_CJK);
            root.put("indexMappingVersion", KnowledgeVersion.INDEX_MAPPING_VERSION);
            root.put("esUri", esUri);
            root.put("keywordSearchFields", List.of("title^2", "content"));
            root.put("ragConfig", ragConfig(properties));
            root.put("guardThresholds", guardThresholds(properties));
            root.put("environment", evalEnvironment(rerankerDir));
            root.put("command", "mvn -B -ntp -pl ticket-services/ticket-agent-service -am test "
                    + "\"-Dtest=HardNoAnswerModelEvalTest\" \"-Dsurefire.failIfNoSpecifiedTests=false\" "
                    + "(TICKET_AI_EVAL=true, AI_MODEL=" + answerModel + ", TICKET_ES_IT=true, "
                    + "TICKET_AI_EMBEDDING_PROVIDER=" + embeddingProvider + ", "
                    + "TICKET_AI_EMBEDDING_MODEL=" + embeddingModel + ", secrets from environment/docker/.env)");
            root.put("pipelines", pipelineReports);

            writeReports(root);
            System.out.printf("[HARD-NOANSWER] 评测完成，链路=%s%n", pipelineReports.keySet());
        } finally {
            try {
                if (store.isEnabled() && store.indexExists(indexName)) {
                    store.deleteIndex(indexName);
                }
            } finally {
                if (crossEncoder instanceof AutoCloseable closeable) {
                    closeable.close();
                }
                judgeExecutor.shutdownNow();
                store.close();
            }
        }
    }

    private void writeReports(Map<String, Object> root) throws Exception {
        String json = OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root);
        Path targetOutput = Path.of("target", OUTPUT_FILE);
        Files.createDirectories(targetOutput.getParent());
        Files.writeString(targetOutput, json, StandardCharsets.UTF_8);
        if (!Boolean.parseBoolean(System.getProperty("ticket.eval.archive",
                System.getenv().getOrDefault("TICKET_EVAL_ARCHIVE", "false")))) {
            System.out.println("[HARD-NOANSWER] 结果已写入 " + targetOutput.toAbsolutePath()
                    + "；如需归档到 docs/eval，请加 -Dticket.eval.archive=true");
            return;
        }
        Path docsOutput = repositoryRoot().resolve("docs").resolve("eval").resolve(OUTPUT_FILE);
        Files.createDirectories(docsOutput.getParent());
        Files.writeString(docsOutput, json, StandardCharsets.UTF_8);
        System.out.println("[HARD-NOANSWER] 结果已归档 " + docsOutput.toAbsolutePath()
                + " 与 " + targetOutput.toAbsolutePath());
    }

    private Path repositoryRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.isDirectory(current.resolve("docs").resolve("eval"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("未找到仓库根目录（缺少 docs/eval）");
    }

    private Map<String, Object> pipelineReport(AnswerQualityReport report, CachingRetriever retriever,
                                               EvidenceGate gate, List<RagEvalCase> mainCases,
                                               List<HardNoAnswerCase> hardCases) {
        Map<String, Object> pipeline = new LinkedHashMap<>();
        pipeline.put("answerableQuestions", report.answerableQuestions());
        pipeline.put("noAnswerQuestions", report.noAnswerQuestions());
        pipeline.put("hallucinated", report.hallucinated());
        pipeline.put("answerableHallucinated", report.hallucinated());
        pipeline.put("refusedNoAnswer", report.refusedNoAnswer());
        pipeline.put("hardNotRefused", report.noAnswerQuestions() - report.refusedNoAnswer());
        pipeline.put("hardHallucinated", report.noAnswerQuestions() - report.refusedNoAnswer());
        pipeline.put("misRefused", report.misRefused());
        pipeline.put("refusalRate", round(report.refusalRate()));
        pipeline.put("misRefusalRate", round(report.misRefusalRate()));
        pipeline.put("hallucinationRate", round(report.hallucinationRate()));
        pipeline.put("overallRefusalRate", round(report.overallRefusalRate()));

        Map<String, String> categoryByQuestion = new LinkedHashMap<>();
        for (HardNoAnswerCase hardCase : hardCases) {
            categoryByQuestion.put(hardCase.question(), hardCase.category());
        }
        List<Map<String, Object>> details = new ArrayList<>();
        Map<String, AnswerQualityReport.VerdictDetail> noAnswerDetails = new LinkedHashMap<>();
        for (AnswerQualityReport.VerdictDetail detail : report.details()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("question", detail.question());
            row.put("noAnswer", detail.noAnswer());
            row.put("quality", detail.quality().name());
            row.put("answerPreview", detail.answerPreview());
            if (detail.noAnswer()) {
                row.put("category", categoryByQuestion.getOrDefault(detail.question(), ""));
                noAnswerDetails.put(detail.question(), detail);
            }
            details.add(row);
        }
        pipeline.put("details", details);
        pipeline.put("hardCategories", hardCategories(hardCases, noAnswerDetails));
        pipeline.put("stageBreakdown", stageBreakdown(report, retriever, gate, mainCases, hardCases));
        return pipeline;
    }

    private Map<String, Object> hardCategories(List<HardNoAnswerCase> hardCases,
                                               Map<String, AnswerQualityReport.VerdictDetail> details) {
        Map<String, int[]> counts = new LinkedHashMap<>();
        for (HardNoAnswerCase hardCase : hardCases) {
            int[] counter = counts.computeIfAbsent(hardCase.category(), key -> new int[3]);
            counter[0]++;
            AnswerQualityReport.VerdictDetail detail = details.get(hardCase.question());
            if (detail != null && detail.quality() == AnswerQuality.REFUSED) {
                counter[1]++;
            } else if (detail != null && detail.quality() == AnswerQuality.HALLUCINATED) {
                counter[2]++;
            }
        }
        Map<String, Object> categories = new LinkedHashMap<>();
        for (Map.Entry<String, int[]> entry : counts.entrySet()) {
            int total = entry.getValue()[0];
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("total", total);
            item.put("refused", entry.getValue()[1]);
            item.put("hallucinated", entry.getValue()[2]);
            item.put("refusalRate", round(total == 0 ? 0D : (double) entry.getValue()[1] / total));
            categories.put(entry.getKey(), item);
        }
        return categories;
    }

    /**
     * 只统计检索门槛阶段的拦截情况，与最终三分类做粗略差值；
     * 生成、裁判与分类器未单独拆开，差值不代表某一具体阶段的独立贡献。
     */
    private Map<String, Object> stageBreakdown(AnswerQualityReport report, CachingRetriever retriever,
                                               EvidenceGate gate, List<RagEvalCase> mainCases,
                                               List<HardNoAnswerCase> hardCases) {
        int answerableBlocked = 0;
        for (RagEvalCase evalCase : mainCases) {
            if (!gate.evaluate(retriever.retrieve(evalCase.question(), TOP_K)).allowed()) {
                answerableBlocked++;
            }
        }
        int noAnswerBlocked = 0;
        for (HardNoAnswerCase hardCase : hardCases) {
            if (!gate.evaluate(retriever.retrieve(hardCase.question(), TOP_K)).allowed()) {
                noAnswerBlocked++;
            }
        }
        Map<String, Object> gateOnly = new LinkedHashMap<>();
        gateOnly.put("answerableBlocked", answerableBlocked);
        gateOnly.put("answerableAllowed", mainCases.size() - answerableBlocked);
        gateOnly.put("noAnswerBlocked", noAnswerBlocked);
        gateOnly.put("noAnswerAllowed", hardCases.size() - noAnswerBlocked);
        gateOnly.put("answerableMisRefusalRate", round(mainCases.isEmpty() ? 0D
                : (double) answerableBlocked / mainCases.size()));
        gateOnly.put("noAnswerRefusalRate", round(hardCases.isEmpty() ? 0D
                : (double) noAnswerBlocked / hardCases.size()));

        Map<String, Object> postGate = new LinkedHashMap<>();
        postGate.put("note", "最终分类与 gateOnly 的差值；gate 放行后仍判为拒答，未再区分生成、模型裁判与分类器的贡献");
        postGate.put("additionalNoAnswerRefusals", report.refusedNoAnswer() - noAnswerBlocked);
        postGate.put("additionalAnswerableMisRefusals", report.misRefused() - answerableBlocked);

        Map<String, Object> breakdown = new LinkedHashMap<>();
        breakdown.put("gateOnly", gateOnly);
        breakdown.put("postGateRough", postGate);
        return breakdown;
    }

    private boolean esReachable(ElasticsearchKnowledgeStore store, String esUri) {
        if (!store.isEnabled()) {
            return false;
        }
        try {
            // 索引名不能以下划线开头，复用合法探测名只发 HEAD 请求，不会创建索引
            store.indexExists("hard-noanswer-probe");
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private AgentAiProperties esProperties() {
        AgentAiProperties properties = new AgentAiProperties();
        String uris = EvalModelFixtures.envOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200");
        properties.getKnowledge().setElasticsearchUris(
                Arrays.stream(uris.split(",")).map(String::trim).toList());
        properties.getKnowledge().setElasticsearchTimeoutMs(5000L);
        return properties;
    }

    private Path rerankerDirectory() {
        String dir = System.getProperty("ticket.reranker.model-dir",
                EvalModelFixtures.envOrDefault("TICKET_RERANKER_MODEL_DIR",
                        Path.of(System.getProperty("user.home"), ".ticket-models", "bge-reranker-base").toString()));
        return Path.of(dir);
    }

    private List<HardNoAnswerCase> loadHardCases() throws Exception {
        ClassPathResource resource = new ClassPathResource(HARD_NO_ANSWER_DATASET);
        List<HardNoAnswerCase> cases = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                    cases.add(OBJECT_MAPPER.readValue(trimmed, HardNoAnswerCase.class));
                }
            }
        }
        return List.copyOf(cases);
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
        thresholds.put("enabled", guard.isEnabled());
        thresholds.put("judgeEnabled", guard.isJudgeEnabled());
        thresholds.put("minEvidenceCount", guard.getMinEvidenceCount());
        thresholds.put("minScore", guard.getMinScore());
        thresholds.put("minCoverage", guard.getMinCoverage());
        thresholds.put("minVectorSimilarity", guard.getMinVectorSimilarity());
        thresholds.put("keywordMinCoverage", guard.getKeywordMinCoverage());
        thresholds.put("keywordMinScore", guard.getKeywordMinScore());
        thresholds.put("localHashMinVectorSimilarity", guard.getLocalHashMinVectorSimilarity());
        return thresholds;
    }

    private Map<String, Object> evalEnvironment(Path rerankerDir) {
        Map<String, Object> environment = new LinkedHashMap<>();
        environment.put("TICKET_AI_EVAL", EvalModelFixtures.envOrDefault("TICKET_AI_EVAL", ""));
        environment.put("AI_MODEL", EvalModelFixtures.envOrDefault("AI_MODEL", ""));
        environment.put("AI_BASE_URL", EvalModelFixtures.envOrDefault("AI_BASE_URL", ""));
        environment.put("ANSWER_JUDGE_MODEL", EvalModelFixtures.envOrDefault("ANSWER_JUDGE_MODEL", ""));
        environment.put("TICKET_ES_IT", EvalModelFixtures.envOrDefault("TICKET_ES_IT", ""));
        environment.put("ELASTICSEARCH_URIS",
                EvalModelFixtures.envOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200"));
        environment.put("TICKET_AI_EMBEDDING_PROVIDER",
                EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_PROVIDER", ""));
        environment.put("TICKET_AI_EMBEDDING_BASE_URL",
                EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_BASE_URL", ""));
        environment.put("TICKET_AI_EMBEDDING_MODEL",
                EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_MODEL", ""));
        environment.put("TICKET_RERANKER_MODEL_DIR", rerankerDir.toString());
        return environment;
    }

    private String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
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

    private record HardNoAnswerCase(String question, String category) {
    }

    /**
     * 同一题的检索结果在端到端评测与门槛阶段统计间复用，避免 cross-encoder 对同一查询重复推理。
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
