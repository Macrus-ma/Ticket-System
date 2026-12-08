package com.ticket.agent.domain.model;

/**
 * 当日调用统计。成功率由 successCalls/totalCalls 计算，平均耗时单位毫秒。
 */
public record AiTraceTodayStats(
        long totalCalls,
        long successCalls,
        double avgLatencyMs,
        long totalTokens
) {
}
