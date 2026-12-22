package com.ticket.agent.rag.embedding;

import com.ticket.agent.config.AgentAiProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

import java.util.List;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ResilientEmbeddingQueryServiceTest {

    @Test
    @DisplayName("相同查询命中查询向量缓存，不重复调用 embedding")
    void cachesQueryVector() {
        EmbeddingModel embedding = mock(EmbeddingModel.class);
        when(embedding.embed("退票手续费")).thenReturn(new float[]{1f, 0f});
        AgentAiProperties properties = new AgentAiProperties();

        ResilientEmbeddingQueryService service = service(embedding, properties);

        List<Float> first = service.embedQuery("退票手续费");
        List<Float> second = service.embedQuery("退票手续费");

        assertThat(first).containsExactly(1f, 0f);
        assertThat(second).isEqualTo(first);
        verify(embedding, times(1)).embed("退票手续费");
    }

    @Test
    @DisplayName("含 PII 的查询绕过向量缓存")
    void skipsCacheForPii() {
        EmbeddingModel embedding = mock(EmbeddingModel.class);
        when(embedding.embed("我的手机号 13800138000")).thenReturn(new float[]{1f, 0f});
        AgentAiProperties properties = new AgentAiProperties();
        ResilientEmbeddingQueryService service = service(embedding, properties);

        service.embedQuery("我的手机号 13800138000");
        service.embedQuery("我的手机号 13800138000");

        verify(embedding, times(2)).embed("我的手机号 13800138000");
    }

    @Test
    @DisplayName("embedding 超时后返回空向量，熔断打开后不再调用模型")
    void timeoutOpensCircuitBreaker() {
        EmbeddingModel embedding = mock(EmbeddingModel.class);
        when(embedding.embed("退票手续费")).thenAnswer(invocation -> {
            try {
                Thread.sleep(5000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new float[0];
            }
            return new float[]{1f, 0f};
        });
        AgentAiProperties properties = new AgentAiProperties();
        properties.getEmbedding().setTimeoutMs(30L);
        properties.getEmbedding().getCircuitBreaker().setFailureThreshold(1);
        ResilientEmbeddingQueryService service = service(embedding, properties);

        assertThat(service.embedQuery("退票手续费")).isEmpty();
        assertThat(service.embedQuery("退票手续费")).isEmpty();
        verify(embedding, times(1)).embed("退票手续费");
    }

    private ResilientEmbeddingQueryService service(EmbeddingModel embedding, AgentAiProperties properties) {
        return new ResilientEmbeddingQueryService(embedding, properties,
                Executors.newVirtualThreadPerTaskExecutor());
    }
}
