package com.ticket.agent.config;

import com.ticket.agent.enums.EvidenceCheckMode;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 助手自有配置。
 * <ul>
 *     <li>{@code enabled} 关闭后不发起任何模型调用，规则助手退化为关键词检索；</li>
 *     <li>{@code models} 多模型清单，按 id 切换（同一个服务可同时接 DeepSeek / 千问等 OpenAI 兼容端点）；</li>
 *     <li>{@code rag} 检索配置：version=1 纯关键词，version=2 向量 + 关键词混合检索 + 重排；</li>
 *     <li>{@code embedding} 向量化配置：默认本地哈希 embedding，零依赖可离线跑；也可切到远程 embedding 接口。</li>
 * </ul>
 */
@Data
@ConfigurationProperties(prefix = "ticket.ai")
public class AgentAiProperties {

    private boolean enabled = true;

    private int maxHistoryMessages = 10;

    /** 默认模型 id，请求未指定 model 时使用 */
    private String defaultModel = "deepseek-chat";

    private List<ModelSpec> models = new ArrayList<>();

    private RagSpec rag = new RagSpec();

    private EmbeddingSpec embedding = new EmbeddingSpec();

    private CircuitBreakerSpec circuitBreaker = new CircuitBreakerSpec();

    private ToolCallingSpec toolCalling = new ToolCallingSpec();

    private OrderIdempotencySpec orderIdempotency = new OrderIdempotencySpec();

    private ConfirmationSpec confirmation = new ConfirmationSpec();

    private KnowledgeSpec knowledge = new KnowledgeSpec();

    private GuardSpec guard = new GuardSpec();

    private BudgetSpec budget = new BudgetSpec();

    private CacheSpec cache = new CacheSpec();

    private RateLimitSpec rateLimit = new RateLimitSpec();

    private Map<String, TaskRoutingSpec> taskRouting = new LinkedHashMap<>();

    @Data
    public static class ModelSpec {

        /** 对外暴露的模型标识，聊天请求用它切换模型 */
        private String id;

        private String baseUrl;

        private String apiKey;

        /** 厂商侧的模型名，如 deepseek-chat / qwen-max */
        private String model;

        private Double temperature = 0.7d;

        private Integer maxTokens;

        /** 每百万输入 token 价格（元）；0 表示未配置，只记录 token 不计成本。 */
        private BigDecimal inputPricePerMillionTokens = BigDecimal.ZERO;

        /** 每百万输出 token 价格（元）。 */
        private BigDecimal outputPricePerMillionTokens = BigDecimal.ZERO;

        public String idOrModel() {
            return id == null || id.isBlank() ? model : id;
        }
    }

    @Data
    public static class RagSpec {

        /** 1：仅关键词 BM25；2：向量 + 关键词混合检索 + 重排 */
        private int version = 2;

        /** 检索后端：默认 es（ES 可用时优先 ES，不可用回退内存/快照）；memory 强制内存 BM25 + 内存向量。 */
        private String retrievalMode = "es";

        /** 最终送给模型的片段数 */
        private int topK = 3;

        /** 每路召回的候选数 = topK × candidateMultiplier */
        private int candidateMultiplier = 3;

        /** RRF 融合常数，经验值 60 */
        private int rrfK = 60;

        /** 是否对融合结果重排 */
        private boolean rerank = true;

        /** 向量召回的余弦相似度下限 */
        private double similarityThreshold = 0.1d;

        /** 重排权重：查询词覆盖率 / 标题命中 / 向量相似度 */
        private double coverageWeight = 0.45d;

        private double titleWeight = 0.15d;

        private double vectorWeight = 0.40d;

        /** cross-encoder 精排：默认开启，模型文件缺失或加载失败时告警并回退启发式重排，不阻止启动。 */
        private CrossEncoderSpec crossEncoder = new CrossEncoderSpec();
    }

    @Data
    public static class CrossEncoderSpec {

        private boolean enabled = true;

        private String modelPath = defaultModelFile("onnx/model_quantized.onnx");

        private String tokenizerPath = defaultModelFile("tokenizer.json");

        private int maxLength = 512;

        private int threadCount = 1;

        /** 只对启发式排序前 N 个候选做 cross-encoder，控制延迟。 */
        private int maxCandidates = 10;

        private static String defaultModelFile(String relativePath) {
            return Path.of(System.getProperty("user.home"), ".ticket-models", "bge-reranker-base", relativePath).
                    toString();
        }
    }

    @Data
    public static class EmbeddingSpec {

        /** openai/ollama：任意 OpenAI 兼容 /embeddings 接口；local：本地哈希向量（离线降级） */
        private String provider = "local";

        private int dimensions = 512;

        private String baseUrl;

        private String apiKey;

        private String model = "text-embedding-v3";

        /** 单次 embedding 查询超时时间；超时后退化为关键词检索 */
        private long timeoutMs = 5000L;

        /** 是否缓存查询向量；只缓存非 PII 查询 */
        private boolean queryCacheEnabled = true;

        private long queryCacheTtlMinutes = 60L;

        private long queryCacheMaxSize = 10_000L;

        private EmbeddingCircuitBreakerSpec circuitBreaker = new EmbeddingCircuitBreakerSpec();

        @Data
        public static class EmbeddingCircuitBreakerSpec {

            /** 连续失败多少次打开 embedding 熔断 */
            private int failureThreshold = 3;

            /** 熔断冷却时间；冷却后半开探测 */
            private long cooldownMs = 30_000L;
        }
    }

    /**
     * 模型熔断参数。为什么可配：不同模型的故障恢复时间差异很大，
     * 线上需要按真实成功率调整阈值与冷却期，而不是硬编码。
     */
    @Data
    public static class CircuitBreakerSpec {

        /** 连续失败多少次打开熔断 */
        private int failureThreshold = 3;

        /** 熔断打开后的冷却时间；冷却结束进入半开，只放一个探测请求 */
        private long cooldownMs = 30_000L;
    }

    /**
     * 工具调用轮次预算。每一轮指一次模型响应触发的工具执行；超过轮次后由内层顾问剥离工具定义，
     * 强制模型基于已有结果收尾，避免循环调用刷 token。
     */
    @Data
    public static class ToolCallingSpec {

        private int maxRounds = 5;

        /** 统一 AGENT 是否开放写工具（下单/改签/退票），默认关闭，开启后仍必须走两步确认。 */
        private boolean agentWriteEnabled = false;
    }

    /**
     * AI 用量预算：按用户自然日和会话累计 token。达到 80% 告警，达到 100% 降级为规则离线回答。
     */
    @Data
    public static class BudgetSpec {

        private boolean enabled = true;

        private long userDailyTokens = 200_000L;

        private long sessionTokens = 50_000L;

        private double warningRatio = 0.8D;

        private long sessionTtlMinutes = 1440L;

        private String exhaustedReply = "当前 AI 用量已达到上限，已降级为规则库离线回答。";
    }

    /** 精确/归一化规则 RAG 答案缓存；只允许公共规则问答使用。 */
    @Data
    public static class CacheSpec {

        private boolean enabled = true;

        private long ttlMinutes = 30L;

        private String promptVersion = "rule-v1";
    }

    /** AI 请求按用户限流（每分钟）。 */
    @Data
    public static class RateLimitSpec {

        private boolean enabled = true;

        private int maxRequestsPerMinute = 30;
    }

    /** 任务到模型与 fallback 的配置；默认模型为空时继续走现有 default-model。 */
    @Data
    public static class TaskRoutingSpec {

        private String model = "";

        private List<String> fallbacks = new ArrayList<>();
    }

    /**
     * 跨轮下单幂等键保留时长。比订单 5 分钟落单窗口更长，覆盖用户隔轮追问、模型重试等场景。
     */
    @Data
    public static class OrderIdempotencySpec {

        private long ttlMinutes = 30;
    }

    /**
     * 写操作两步确认单有效期；确认单一次性消费，参数指纹变化后必须重新确认。
     */
    @Data
    public static class ConfirmationSpec {

        private long ttlMinutes = 5;
    }

    /**
     * 知识库版本与向量索引配置。
     * <p>
     * 版本切换采用「短轮询 active 版本」而不是广播：多实例只需各自每秒读一次 DB 中的 active 指针，
     * 发布/回滚提交后最多延迟一个轮询周期生效，避免引入额外的消息中间件依赖。
     * </p>
     */
    @Data
    public static class KnowledgeSpec {

        /** 当前生效版本的轮询间隔；每次检索最多回源一次 DB */
        private long versionPollIntervalMs = 2000L;

        /** 每个版本一个 ES 索引：{prefix}-v{versionNo} */
        private String indexPrefix = "ticket-knowledge";

        /** ES 多节点地址，逗号分隔；为空时跳过 ES，仅使用 Redis 快照或关键词 */
        private List<String> elasticsearchUris = new ArrayList<>();

        private String elasticsearchUsername;

        private String elasticsearchPassword;

        /** ES 单次请求超时，避免集群故障时拖慢聊天 */
        private long elasticsearchTimeoutMs = 3000L;

        /** Redis 当前版本向量快照保留天数；过期后降级关键词，重建索引/回滚会重新写入 */
        private long snapshotTtlDays = 30L;

        private String snapshotKeyPrefix = "ticket:agent:knowledge:snapshot";
    }

    /**
     * 拒答门槛与生成后模型裁判配置。阈值来自 41+3 题与留出集的校准结果，可按线上误拒率调整。
     */
    @Data
    public static class GuardSpec {

        private boolean enabled = true;

        /** 命中片段数下限 */
        private int minEvidenceCount = 1;

        /** 重排分下限（关键词降级模式使用覆盖率折算分） */
        private double minScore = 0.25d;

        /** 查询词覆盖率下限 */
        private double minCoverage = 0.036d;

        /** 向量相似度下限，仅混合检索模式下生效，避免关键词降级被误拒 */
        private double minVectorSimilarity = 0.47d;

        /** 关键词降级/本地哈希向量的覆盖率下限：与真实语义 embedding 分布不同，单独校准 */
        private double keywordMinCoverage = 0.2d;

        /** 关键词降级/本地哈希向量的重排分下限 */
        private double keywordMinScore = 0.3d;

        /** 本地哈希向量的相似度下限（无语义泛化能力，阈值远低于真实 embedding） */
        private double localHashMinVectorSimilarity = 0.15d;

        /** 生成后裁判开关；关闭后只保留检索门槛 */
        private boolean judgeEnabled = true;

        /** 独立裁判模型 id；留空表示复用当前回答模型 */
        private String judgeModel = "";

        /** 回答证据校验生效模式：OFF 关闭，SHADOW 影子观察，ENFORCE 强制执行 */
        private EvidenceCheckMode evidenceCheckMode = EvidenceCheckMode.SHADOW;

        /** 工具结果 JSON 契约与裁判证据无损保真/优先裁剪开关 */
        private boolean evidenceFidelityEnabled = true;

        /** 高风险场景专用独立裁判模型 id；必须与回答模型不同，未配置时高风险裁判 fail-closed */
        private String independentJudgeModel = "";

        /** 普通裁判的备用模型列表，主裁判模型失败时按顺序尝试 */
        private List<String> judgeFallbackModels = new ArrayList<>();

        /** 裁判专用熔断配置，按裁判模型 id 独立计数 */
        private JudgeCircuitBreakerSpec judgeCircuitBreaker = new JudgeCircuitBreakerSpec();

        /** 裁判超时毫秒；超时按 fail-closed 拒答 */
        private long judgeTimeoutMs = 15000L;

        /** 门槛不足或裁判判定不支持的固定拒答文案 */
        private String refusalReply =
                "抱歉，当前未找到足以支持该回答的依据，无法回答该问题。请补充信息或查看平台官方说明。";

        /** 裁判判定 partial 时追加的降级提示 */
        private String partialNotice = "\n\n提示：以上回答的部分内容缺少检索证据的完全支持，请以官方规则原文为准。";

        /**
         * 裁判模型熔断参数。裁判与聊天模型分开计数，避免聊天模型故障影响裁判，
         * 也避免裁判自身连续失败拖慢每次回答。
         */
        @Data
        public static class JudgeCircuitBreakerSpec {

            /** 同一裁判模型连续失败多少次打开熔断 */
            private int failureThreshold = 3;

            /** 熔断打开后的冷却时间（毫秒） */
            private long cooldownMs = 30_000L;
        }
    }
}
