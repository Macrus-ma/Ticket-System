package com.ticket.agent.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.agent.domain.model.AiTrace;
import com.ticket.agent.domain.model.AiTraceTodayStats;
import com.ticket.agent.domain.repository.AiTraceRepository;
import com.ticket.agent.infrastructure.persistence.converter.AiTraceConverter;
import com.ticket.agent.infrastructure.persistence.mapper.AiTraceMapper;
import com.ticket.agent.infrastructure.persistence.mapper.TodayStatsRow;
import com.ticket.agent.infrastructure.persistence.po.AiTracePO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * AI 链路仓储实现。写链路不抛业务异常，避免因为观测失败影响主流程（调用方仍会兜底）。
 */
@Repository
@RequiredArgsConstructor
public class AiTraceRepositoryImpl implements AiTraceRepository {

    private final AiTraceMapper aiTraceMapper;
    private final AiTraceConverter aiTraceConverter;

    @Override
    public void save(AiTrace trace) {
        AiTracePO po = aiTraceConverter.toPO(trace);
        aiTraceMapper.insert(po);
    }

    @Override
    public List<AiTrace> listLatest(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<AiTracePO> rows = aiTraceMapper.selectList(new LambdaQueryWrapper<AiTracePO>().
                orderByDesc(AiTracePO::getCreateTime).
                last("LIMIT " + safeLimit));
        return rows.stream().map(aiTraceConverter::toDomain).toList();
    }

    @Override
    public AiTraceTodayStats todayStats(LocalDateTime begin) {
        TodayStatsRow row = aiTraceMapper.selectTodayStats(begin);
        // 聚合 SQL 必定返回一行，且各列已用 COALESCE 兜底为 0，无需再逐列判空
        return new AiTraceTodayStats(row.getTotalCount(), row.getSuccessCount(),
                row.getAvgLatencyMs().doubleValue(), row.getTotalTokens());
    }

    @Override
    public Optional<AiTrace> findLatestByConversationId(String chatId, Long userId) {
        AiTracePO po = aiTraceMapper.selectOne(new LambdaQueryWrapper<AiTracePO>().
                eq(AiTracePO::getConversationId, chatId).
                eq(AiTracePO::getUserId, userId).
                orderByDesc(AiTracePO::getCreateTime, AiTracePO::getId).
                last("LIMIT 1"));
        return Optional.ofNullable(aiTraceConverter.toDomain(po));
    }
}
