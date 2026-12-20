package com.ticket.agent.infrastructure.metrics;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * RAG/reranker readiness 指标：1 表示实际生效，0 表示未启用或回退启发式。
 */
@Component
@RequiredArgsConstructor
public class RagStatusMetrics {

    private static final Logger log = LoggerFactory.getLogger(RagStatusMetrics.class);

    private final MeterRegistry meterRegistry;

    private final HybridRetriever hybridRetriever;

    private final AgentAiProperties agentAiProperties;

    @PostConstruct
    public void register() {
        try {
            Gauge.builder("rag.reranker.active", hybridRetriever,
                            retriever -> retriever.isCrossEncoderActive() ? 1 : 0).
                    description("RAG cross-encoder 是否实际启用：1=启用 0=启发式回退").
                    strongReference(true).
                    register(meterRegistry);
            Gauge.builder("rag.reranker.enabled", agentAiProperties,
                            properties -> properties.getRag().getCrossEncoder().isEnabled() ? 1 : 0).
                    description("RAG cross-encoder 配置是否启用：1=启用 0=关闭").
                    strongReference(true).
                    register(meterRegistry);
        } catch (RuntimeException e) {
            log.warn("注册 RAG reranker 状态指标失败", e);
        }
    }
}
