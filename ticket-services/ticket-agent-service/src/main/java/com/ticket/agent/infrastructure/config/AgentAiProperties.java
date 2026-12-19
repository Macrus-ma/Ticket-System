package com.ticket.agent.infrastructure.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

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

        public String idOrModel() {
            return id == null || id.isBlank() ? model : id;
        }
    }

    @Data
    public static class RagSpec {

        /** 1：仅关键词 BM25；2：向量 + 关键词混合检索 + 重排 */
        private int version = 2;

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
        private double coverageWeight = 0.55d;

        private double titleWeight = 0.25d;

        private double vectorWeight = 0.20d;
    }

    @Data
    public static class EmbeddingSpec {

        /** local：本地哈希向量（离线可用）；openai：任意 OpenAI 兼容 /embeddings 接口 */
        private String provider = "local";

        private int dimensions = 512;

        private String baseUrl;

        private String apiKey;

        private String model = "text-embedding-v3";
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
}
