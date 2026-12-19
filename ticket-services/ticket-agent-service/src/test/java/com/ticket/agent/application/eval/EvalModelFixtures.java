package com.ticket.agent.application.eval;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.embedding.LocalHashEmbeddingModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.util.StringUtils;

/**
 * 真实评测夹具：需要显式环境变量才连真实 embedding/chat 模型，普通单测不会走到网络。
 * 密钥只从环境变量读取，绝不写入结果文件或日志。
 */
final class EvalModelFixtures {

    private EvalModelFixtures() {
    }

    static EmbeddingModel embeddingFromEnv(AgentAiProperties properties) {
        String baseUrl = System.getenv("TICKET_AI_EMBEDDING_BASE_URL");
        if (StringUtils.hasText(baseUrl)) {
            String apiKey = envOrDefault("TICKET_AI_EMBEDDING_API_KEY", "ollama");
            OpenAiEmbeddingOptions options = OpenAiEmbeddingOptions.builder().
                    baseUrl(baseUrl).
                    model(envOrDefault("TICKET_AI_EMBEDDING_MODEL", "qwen3-embedding:0.6b")).
                    apiKey(apiKey).
                    build();
            return new OpenAiEmbeddingModel(options);
        }
        return new LocalHashEmbeddingModel(properties.getEmbedding().getDimensions());
    }

    /** 让拒答门槛选择与真实 embedding/本地哈希一致的阈值口径 */
    static void configureEmbeddingProvider(AgentAiProperties properties) {
        String baseUrl = System.getenv("TICKET_AI_EMBEDDING_BASE_URL");
        properties.getEmbedding().setProvider(StringUtils.hasText(baseUrl)
                ? envOrDefault("TICKET_AI_EMBEDDING_PROVIDER", "openai") : "local");
    }

    static String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
