package com.ticket.trade.repository.impl.ticket;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.trade.entity.ticket.TicketChange;
import com.ticket.trade.mapper.ticket.TicketChangeMapper;
import com.ticket.trade.repository.ticket.TicketChangeRepository;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class TicketChangeRepositoryImpl extends ServiceImpl<TicketChangeMapper, TicketChange>
        implements TicketChangeRepository {

    @Override
    public Optional<TicketChange> findByChangeNo(String changeNo) {
        return Optional.ofNullable(baseMapper.selectOne(Wrappers.<TicketChange>lambdaQuery().
                eq(TicketChange::getChangeNo, changeNo)));
    }

    @Override
    public Optional<TicketChange> findLatestByTicketId(Long ticketId) {
        return Optional.ofNullable(baseMapper.selectOne(Wrappers.<TicketChange>lambdaQuery().
                eq(TicketChange::getTicketId, ticketId).
                orderByDesc(TicketChange::getId).
                last("LIMIT 1")));
    }

    @Override
    public List<TicketChange> findDue(LocalDateTime now, int limit) {
        return baseMapper.selectList(Wrappers.<TicketChange>lambdaQuery().
                eq(TicketChange::getStatus, TicketChange.STATUS_PROCESSING).
                le(TicketChange::getNextAttemptAt, now).
                orderByAsc(TicketChange::getNextAttemptAt, TicketChange::getId).
                last("LIMIT " + Math.max(1, limit)));
    }

    @Override
    public List<TicketChange> findPendingPay(LocalDateTime now, int limit) {
        return baseMapper.selectList(Wrappers.<TicketChange>lambdaQuery().
                eq(TicketChange::getStatus, TicketChange.STATUS_PENDING_PAY).
                le(TicketChange::getNextAttemptAt, now).
                orderByAsc(TicketChange::getNextAttemptAt, TicketChange::getId).
                last("LIMIT " + Math.max(1, limit)));
    }

    @Override
    public List<TicketChange> findRefundDue(LocalDateTime now, int limit) {
        return baseMapper.selectList(Wrappers.<TicketChange>lambdaQuery().
                le(TicketChange::getNextAttemptAt, now).
                and(wrapper -> wrapper.
                        eq(TicketChange::getRefundStatus, TicketChange.REFUND_STATUS_PROCESSING).
                        or(inner -> inner.
                                eq(TicketChange::getRefundStatus, TicketChange.REFUND_STATUS_NONE).
                                and(none -> none.
                                        nested(status2 -> status2.
                                                eq(TicketChange::getStatus, TicketChange.STATUS_SUCCESS).
                                                lt(TicketChange::getPriceDiff, BigDecimal.ZERO)).
                                        or(status3 -> status3.
                                                eq(TicketChange::getStatus, TicketChange.STATUS_FAILED).
                                                isNotNull(TicketChange::getPayBillNo).
                                                ne(TicketChange::getPayBillNo, ""))))).
                orderByAsc(TicketChange::getNextAttemptAt, TicketChange::getId).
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

    @Override
    public int updateToSeatInfo(Long id, String toSeatInfo) {
        return baseMapper.updateToSeatInfo(id, nullToEmpty(toSeatInfo));
    }

    @Override
    public int markPendingPay(Long id, String payChannel, String payBillNo, LocalDateTime payExpireAt,
                              LocalDateTime nextAttemptAt) {
        return baseMapper.markPendingPay(id, nullToEmpty(payChannel), payBillNo, payExpireAt, nextAttemptAt);
    }

    @Override
    public int markPaid(Long id, LocalDateTime paidTime, LocalDateTime nextAttemptAt) {
        return baseMapper.markPaid(id, paidTime, nextAttemptAt);
    }

    @Override
    public int markPendingRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason) {
        return baseMapper.markPendingRetry(id, retryCount, nextAttemptAt, truncate(failReason));
    }

    @Override
    public int markFailedFromPending(Long id, String failReason, LocalDateTime completedAt) {
        return baseMapper.markFailedFromPending(id, truncate(failReason), completedAt);
    }

    @Override
    public int markRefundInitiated(Long id, String refundRequestNo, String refundPurpose,
                                   LocalDateTime nextAttemptAt) {
        return baseMapper.markRefundInitiated(id, refundRequestNo, nullToEmpty(refundPurpose), nextAttemptAt);
    }

    @Override
    public int markRefundSuccess(Long id) {
        return baseMapper.markRefundSuccess(id);
    }

    @Override
    public int markRefundFailed(Long id, String failReason) {
        return baseMapper.markRefundFailed(id, truncate(failReason));
    }

    @Override
    public int markRefundRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason) {
        return baseMapper.markRefundRetry(id, retryCount, nextAttemptAt, truncate(failReason));
    }

    @Override
    public int scheduleLateCheck(Long id, int retryCount, LocalDateTime nextAttemptAt) {
        return baseMapper.scheduleLateCheck(id, retryCount, nextAttemptAt);
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 255 ? value.substring(0, 255) : value;
    }
}
