package com.ticket.agent.application;

import com.ticket.agent.application.cache.AgentKvStore;
import com.ticket.agent.application.cache.AgentKvStoreException;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * AI 对话按用户分钟级限流；缓存不可用时 fail-open，避免限流存储故障阻塞正常请求。
 */
@Service
public class AiRateLimitService {

    private static final Logger log = LoggerFactory.getLogger(AiRateLimitService.class);

    private final AgentKvStore kvStore;

    private final AgentAiProperties properties;

    public AiRateLimitService(AgentKvStore kvStore, AgentAiProperties properties) {
        this.kvStore = kvStore;
        this.properties = properties;
    }

    public boolean tryAcquire(Long userId) {
        AgentAiProperties.RateLimitSpec spec = properties.getRateLimit();
        if (!spec.isEnabled() || userId == null) {
            return true;
        }
        long minute = System.currentTimeMillis() / 60_000L;
        try {
            long count = kvStore.increment("ticket:agent:rate:" + userId + ":" + minute, 1L,
                    Duration.ofSeconds(60));
            return count <= Math.max(1, spec.getMaxRequestsPerMinute());
        } catch (AgentKvStoreException e) {
            log.warn("AI 限流计数不可用，本次放行 userId={}", userId, e);
            return true;
        }
    }
}
