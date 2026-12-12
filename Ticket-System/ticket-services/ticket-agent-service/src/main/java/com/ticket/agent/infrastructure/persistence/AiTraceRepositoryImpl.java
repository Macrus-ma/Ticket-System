package com.ticket.agent.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.agent.domain.model.AiTrace;
import com.ticket.agent.domain.model.AiTraceTodayStats;
import com.ticket.agent.domain.repository.AiTraceRepository;
import com.ticket.agent.infrastructure.persistence.converter.AiTraceConverter;
import com.ticket.agent.infrastructure.persistence.mapper.AiTraceMapper;
import com.ticket.agent.infrastructure.persistence.mapper.TodayStatsRow;
import com.ticket.agent.infrastructure.persistence.po.AiTracePO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

/**
 * AI 链路仓储实现。写链路不抛业务异常，避免因为观测失败影响主流程（调用方仍会兜底）。
 */
@Repository
public class AiTraceRepositoryImpl implements AiTraceRepository {

    private final AiTraceMapper aiTraceMapper;
    private final AiTraceConverter aiTraceConverter;

    public AiTraceRepositoryImpl(AiTraceMapper aiTraceMapper, AiTraceConverter aiTraceConverter) {
        this.aiTraceMapper = aiTraceMapper;
        this.aiTraceConverter = aiTraceConverter;
    }

    @Override
    public void save(AiTrace trace) {
        AiTracePO po = aiTraceConverter.toPO(trace);
        aiTraceMapper.insert(po);
    }

    @Override
    public List<AiTrace> listLatest(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<AiTracePO> rows = aiTraceMapper.selectList(new LambdaQueryWrapper<AiTracePO>()
                .orderByDesc(AiTracePO::getCreateTime)
                .last("LIMIT " + safeLimit));
        return rows.stream().map(aiTraceConverter::toDomain).toList();
    }

    @Override
    public AiTraceTodayStats todayStats(LocalDateTime begin) {
        TodayStatsRow row = aiTraceMapper.selectTodayStats(begin);
        if (row == null) {
            return new AiTraceTodayStats(0L, 0L, 0D, 0L);
        }
        long total = row.getTotalCount() == null ? 0L : row.getTotalCount();
        long success = row.getSuccessCount() == null ? 0L : row.getSuccessCount();
        double avgLatency = row.getAvgLatencyMs() == null ? 0D : row.getAvgLatencyMs().doubleValue();
        long tokens = row.getTotalTokens() == null ? 0L : row.getTotalTokens();
        return new AiTraceTodayStats(total, success, avgLatency, tokens);
    }
}
