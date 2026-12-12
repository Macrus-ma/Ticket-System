package com.ticket.agent.interfaces.dto;

import java.time.LocalDateTime;

/**
 * 调用链路列表项。
 */
public record TraceResponse(
        String traceId,
        String conversationId,
        String model,
        String requestType,
        int promptTokens,
        int completionTokens,
        int totalTokens,
        int latencyMs,
        boolean success,
        String errorMessage,
        LocalDateTime createTime
) {
}
