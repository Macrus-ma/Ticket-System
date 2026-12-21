package com.ticket.trade.repository.impl.ticket;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.mapper.ticket.TicketRefundMapper;
import com.ticket.trade.repository.ticket.TicketRefundRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class TicketRefundRepositoryImpl extends ServiceImpl<TicketRefundMapper, TicketRefund>
        implements TicketRefundRepository {

    @Override
    public Optional<TicketRefund> findByRefundNo(String refundNo) {
        return Optional.ofNullable(baseMapper.selectOne(Wrappers.<TicketRefund>lambdaQuery().
                eq(TicketRefund::getRefundNo, refundNo)));
    }

    @Override
    public Optional<TicketRefund> findByOrderNumberAndType(String orderNumber, int refundType) {
        return Optional.ofNullable(baseMapper.selectOne(Wrappers.<TicketRefund>lambdaQuery().
                eq(TicketRefund::getOrderNumber, orderNumber).
                eq(TicketRefund::getRefundType, refundType).
                orderByDesc(TicketRefund::getId).
                last("LIMIT 1")));
    }

    @Override
    public Optional<TicketRefund> findLatestByTicketIdAndType(Long ticketId, int refundType) {
        return Optional.ofNullable(baseMapper.selectOne(Wrappers.<TicketRefund>lambdaQuery().
                eq(TicketRefund::getTicketId, ticketId).
                eq(TicketRefund::getRefundType, refundType).
                orderByDesc(TicketRefund::getId).
                last("LIMIT 1")));
    }

    @Override
    public List<TicketRefund> findDue(LocalDateTime now, int limit) {
        return baseMapper.selectList(Wrappers.<TicketRefund>lambdaQuery().
                eq(TicketRefund::getStatus, TicketRefund.STATUS_PROCESSING).
                le(TicketRefund::getNextAttemptAt, now).
                orderByAsc(TicketRefund::getNextAttemptAt).
                orderByAsc(TicketRefund::getId).
                last("LIMIT " + Math.max(1, limit)));
    }

    @Override
    public int markSuccess(Long id, LocalDateTime completedAt) {
        return baseMapper.markSuccess(id, completedAt);
    }

    @Override
    public int markFailed(Long id, String failReason, LocalDateTime completedAt) {
        return baseMapper.markFailed(id, truncate(failReason), completedAt);
    }

    @Override
    public int markRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason) {
        return baseMapper.markRetry(id, retryCount, nextAttemptAt, truncate(failReason));
    }

    private String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 255 ? value.substring(0, 255) : value;
    }
}
