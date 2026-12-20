package com.ticket.agent.domain.repository;

import com.ticket.agent.domain.model.AiTrace;
import com.ticket.agent.domain.model.AiTraceTodayStats;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * AI 调用链路仓储：写多读少，读侧只提供最近记录与当日汇总。
 */
public interface AiTraceRepository {

    void save(AiTrace trace);

    List<AiTrace> listLatest(int limit);

    AiTraceTodayStats todayStats(LocalDateTime begin);

    /**
     * 按会话与用户找最近一次调用链路，用于反馈未传 traceId 时补齐归属链路。
     * 默认空实现兼容内存/评测替身，生产仓储实现覆盖为真实查询。
     */
    default Optional<AiTrace> findLatestByConversationId(String chatId, Long userId) {
        return Optional.empty();
    }
}
