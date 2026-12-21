package com.ticket.trade.repository.impl.ticket;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.common.core.api.PageResult;
import com.ticket.trade.dto.ticket.RiskDecisionQuery;
import com.ticket.trade.entity.ticket.RiskDecisionLog;
import com.ticket.trade.mapper.ticket.RiskDecisionMapper;
import com.ticket.trade.repository.ticket.RiskDecisionRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;

@Repository
public class RiskDecisionRepositoryImpl extends ServiceImpl<RiskDecisionMapper, RiskDecisionLog>
        implements RiskDecisionRepository {

    @Override
    public int countByClientIpSince(String clientIp, LocalDateTime since) {
        return baseMapper.countByClientIpSince(clientIp, since);
    }

    @Override
    public int countDistinctUsersByDeviceSince(String deviceHash, Long currentUserId, LocalDateTime since) {
        return baseMapper.countDistinctUsersByDeviceSince(deviceHash, currentUserId, since);
    }

    @Override
    public PageResult<RiskDecisionLog> page(RiskDecisionQuery query, int page, int size) {
        LambdaQueryWrapper<RiskDecisionLog> wrapper = Wrappers.<RiskDecisionLog>lambdaQuery().
                eq(query.userId() != null, RiskDecisionLog::getUserId, query.userId()).
                eq(query.orderNumber() != null && !query.orderNumber().isBlank(),
                        RiskDecisionLog::getOrderNumber, query.orderNumber()).
                eq(query.decision() != null && !query.decision().isBlank(),
                        RiskDecisionLog::getDecision, query.decision()).
                ge(query.from() != null, RiskDecisionLog::getCreateTime, query.from()).
                le(query.to() != null, RiskDecisionLog::getCreateTime, query.to()).
                orderByDesc(RiskDecisionLog::getCreateTime).
                orderByDesc(RiskDecisionLog::getId);
        Page<RiskDecisionLog> result = baseMapper.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(result.getRecords(), result.getTotal(), page, size);
    }
}
