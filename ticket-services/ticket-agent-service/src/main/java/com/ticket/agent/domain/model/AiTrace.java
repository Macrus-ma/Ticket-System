package com.ticket.agent.domain.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 一次模型调用的可观测记录。成功与失败都要落库，失败原因写入 errorMessage 便于统计。
 */
public record AiTrace(
        Long id,
        String traceId,
        String conversationId,
        Long userId,
        String model,
        String requestType,
        int promptTokens,
        int completionTokens,
        int totalTokens,
        int latencyMs,
        BigDecimal estimatedCost,
        int success,
        String errorMessage,
        LocalDateTime createTime
) {
}
