package com.ticket.agent.service.impl;

import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.dto.TokenUsage;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 按模型配置估算一次模型调用成本。价格未配置（0）时返回 0，成本治理仍保留 token 统计。
 */
@Service
public class AiCostCalculator {

    private static final BigDecimal ONE_MILLION = BigDecimal.valueOf(1_000_000L);

    private final AgentAiProperties properties;

    public AiCostCalculator(AgentAiProperties properties) {
        this.properties = properties;
    }

    public BigDecimal estimate(String modelId, TokenUsage usage) {
        if (usage == null || !StringUtils.hasText(modelId)) {
            return BigDecimal.ZERO;
        }
        AgentAiProperties.ModelSpec spec = findModel(modelId);
        if (spec == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal inputPrice = spec.getInputPricePerMillionTokens() == null
                ? BigDecimal.ZERO : spec.getInputPricePerMillionTokens();
        BigDecimal outputPrice = spec.getOutputPricePerMillionTokens() == null
                ? BigDecimal.ZERO : spec.getOutputPricePerMillionTokens();
        BigDecimal promptCost = BigDecimal.valueOf(Math.max(0, usage.promptTokens())).
                multiply(inputPrice).divide(ONE_MILLION, 6, RoundingMode.HALF_UP);
        BigDecimal completionCost = BigDecimal.valueOf(Math.max(0, usage.completionTokens())).
                multiply(outputPrice).divide(ONE_MILLION, 6, RoundingMode.HALF_UP);
        return promptCost.add(completionCost).setScale(6, RoundingMode.HALF_UP);
    }

    private AgentAiProperties.ModelSpec findModel(String modelId) {
        for (AgentAiProperties.ModelSpec spec : properties.getModels()) {
            if (modelId.equals(spec.idOrModel()) || modelId.equals(spec.getModel())) {
                return spec;
            }
        }
        return null;
    }
}
