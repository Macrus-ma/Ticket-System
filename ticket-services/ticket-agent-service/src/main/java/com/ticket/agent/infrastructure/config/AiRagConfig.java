package com.ticket.agent.infrastructure.config;

import com.ticket.agent.infrastructure.rag.embedding.LocalHashEmbeddingModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

/**
 * 向量检索装配。
 * <p>
 * Embedding 有两种实现：默认接任何 OpenAI 兼容的 /embeddings 接口（如本机 Ollama 的
 * qwen3-embedding:0.6b，或远程 text-embedding-v3），或本地哈希向量（离线、确定性降级）。
 * 向量主索引由 {@code RuntimeKnowledgeVectorIndex} 走 ES 集群 + Redis 快照；这里仍保留进程内
 * SimpleVectorStore Bean 供离线评测/单测直接构造索引。
 * </p>
 */
@Configuration(proxyBeanMethods = false)
public class AiRagConfig {

    private static final Logger log = LoggerFactory.getLogger(AiRagConfig.class);

    @Bean
    public EmbeddingModel knowledgeEmbeddingModel(AgentAiProperties properties) {
        AgentAiProperties.EmbeddingSpec spec = properties.getEmbedding();
        boolean remote = "openai".equalsIgnoreCase(spec.getProvider()) || "ollama".equalsIgnoreCase(spec.getProvider());
        if (remote && StringUtils.hasText(spec.getBaseUrl())) {
            try {
                // 本地 Ollama 的 OpenAI 兼容端点不校验 Key，未配置时用占位符满足客户端构造要求
                String apiKey = StringUtils.hasText(spec.getApiKey()) ? spec.getApiKey().trim() : "not-required";
                OpenAiEmbeddingOptions options = OpenAiEmbeddingOptions.builder().
                        model(spec.getModel()).
                        baseUrl(spec.getBaseUrl()).
                        apiKey(apiKey).
                        build();
                log.info("使用远程 embedding：baseUrl={} model={}", spec.getBaseUrl(), spec.getModel());
                return new OpenAiEmbeddingModel(options);
            } catch (RuntimeException e) {
                log.warn("远程 embedding 初始化失败，回退本地哈希向量", e);
            }
        }
        log.info("使用本地哈希 embedding，维度 {}", spec.getDimensions());
        return new LocalHashEmbeddingModel(spec.getDimensions());
    }

    @Bean
    public VectorStore knowledgeVectorStore(EmbeddingModel knowledgeEmbeddingModel) {
        return SimpleVectorStore.builder(knowledgeEmbeddingModel).build();
    }
}
