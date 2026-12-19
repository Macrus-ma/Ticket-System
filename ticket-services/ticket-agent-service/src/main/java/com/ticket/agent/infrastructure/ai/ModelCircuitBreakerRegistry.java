package com.ticket.agent.infrastructure.ai;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按模型隔离的熔断器注册表。一个供应商故障不应该把所有模型一起熔断：
 * 每个模型独立计数、冷却和半开探测，模型路由按各自熔断状态决定是否尝试与切换。
 */
@Component
public class ModelCircuitBreakerRegistry {

    private final AgentAiProperties properties;

    private final java.util.Map<String, ModelCircuitBreaker> breakers = new ConcurrentHashMap<>();

    public ModelCircuitBreakerRegistry(AgentAiProperties properties) {
        this.properties = properties;
    }

    public ModelCircuitBreaker breaker(String modelId) {
        String key = modelId == null ? "" : modelId;
        return breakers.computeIfAbsent(key, ignored -> new ModelCircuitBreaker(properties));
    }

    /** 配置中可能出现的模型 id（仅用于注册指标，不代表当前可用）。 */
    public List<String> modelIds() {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        if (StringUtils.hasText(properties.getDefaultModel())) {
            ids.add(properties.getDefaultModel().trim());
        }
        properties.getModels().forEach(spec -> {
            if (StringUtils.hasText(spec.idOrModel())) {
                ids.add(spec.idOrModel());
            }
        });
        return List.copyOf(ids);
    }
}
