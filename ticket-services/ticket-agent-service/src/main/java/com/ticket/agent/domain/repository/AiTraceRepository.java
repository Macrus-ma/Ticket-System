package com.ticket.agent.domain.repository;

import com.ticket.agent.domain.model.AiTrace;
import com.ticket.agent.domain.model.AiTraceTodayStats;

import java.time.LocalDateTime;
import java.util.List;

/**
 * AI 调用链路仓储：写多读少，读侧只提供最近记录与当日汇总。
 */
public interface AiTraceRepository {

    void save(AiTrace trace);

    List<AiTrace> listLatest(int limit);

    AiTraceTodayStats todayStats(LocalDateTime begin);
}
