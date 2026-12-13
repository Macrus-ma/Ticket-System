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
 * Embedding 有两种实现：默认本地哈希向量（离线、确定性），或任何 OpenAI 兼容的 /embeddings 接口
 * （如阿里百炼 text-embedding-v3）。向量库用 Spring AI 的 {@link SimpleVectorStore}（进程内内存），
 * 启动时把规则知识库全量灌进去；重启即重建，无需外部依赖。
 * </p>
 */
@Configuration(proxyBeanMethods = false)
public class AiRagConfig {

    private static final Logger log = LoggerFactory.getLogger(AiRagConfig.class);

    @Bean
    public EmbeddingModel knowledgeEmbeddingModel(AgentAiProperties properties) {
        AgentAiProperties.EmbeddingSpec spec = properties.getEmbedding();
        if ("openai".equalsIgnoreCase(spec.getProvider()) && StringUtils.hasText(spec.getApiKey())) {
            try {
                OpenAiEmbeddingOptions options = OpenAiEmbeddingOptions.builder().
                        model(spec.getModel()).
                        baseUrl(spec.getBaseUrl()).
                        apiKey(spec.getApiKey().trim()).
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
