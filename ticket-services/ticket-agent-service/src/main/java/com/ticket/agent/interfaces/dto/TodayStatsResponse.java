package com.ticket.agent.interfaces.dto;

/**
 * 今日调用统计。
 */
public record TodayStatsResponse(
        long totalCalls,
        long successCalls,
        double successRate,
        double avgLatencyMs,
        long totalTokens
) {
}
