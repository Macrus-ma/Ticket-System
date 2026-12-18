package com.ticket.ticket.infrastructure.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.ticket.domain.model.TicketRefund;
import com.ticket.ticket.domain.repository.TicketRefundRepository;
import com.ticket.ticket.infrastructure.persistence.mapper.TicketRefundMapper;
import com.ticket.ticket.infrastructure.persistence.po.TicketRefundPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class TicketRefundRepositoryImpl implements TicketRefundRepository {

    private final TicketRefundMapper refunds;

    public TicketRefundRepositoryImpl(TicketRefundMapper refunds) {
        this.refunds = refunds;
    }

    @Override
    public void insert(TicketRefund refund) {
        TicketRefundPO po = new TicketRefundPO();
        po.setId(refund.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : refund.id());
        po.setRefundNo(refund.refundNo());
        po.setRefundType(refund.refundType());
        po.setTicketId(refund.ticketId());
        po.setTicketCode(refund.ticketCode() == null ? "" : refund.ticketCode());
        po.setOrderNumber(refund.orderNumber());
        po.setUserId(refund.userId());
        po.setPaidAmount(refund.paidAmount());
        po.setFeeAmount(refund.feeAmount());
        po.setRefundAmount(refund.refundAmount());
        po.setFeeRate(refund.feeRate());
        po.setStatus(refund.status());
        po.setReason(refund.reason() == null ? "" : refund.reason());
        po.setFailReason(refund.failReason() == null ? "" : refund.failReason());
        po.setRetryCount(refund.retryCount() == null ? 0 : refund.retryCount());
        po.setNextAttemptAt(refund.nextAttemptAt() == null ? LocalDateTime.now() : refund.nextAttemptAt());
        po.setCompletedAt(refund.completedAt());
        po.setCreateTime(refund.createTime() == null ? LocalDateTime.now() : refund.createTime());
        refunds.insert(po);
    }

    @Override
    public Optional<TicketRefund> findByRefundNo(String refundNo) {
        return Optional.ofNullable(refunds.selectOne(Wrappers.<TicketRefundPO>lambdaQuery().
                eq(TicketRefundPO::getRefundNo, refundNo))).map(this::toDomain);
    }

    @Override
    public Optional<TicketRefund> findByOrderNumberAndType(String orderNumber, int refundType) {
        return Optional.ofNullable(refunds.selectOne(Wrappers.<TicketRefundPO>lambdaQuery().
                eq(TicketRefundPO::getOrderNumber, orderNumber).
                eq(TicketRefundPO::getRefundType, refundType).
                orderByDesc(TicketRefundPO::getId).
                last("LIMIT 1"))).map(this::toDomain);
    }

    @Override
    public Optional<TicketRefund> findLatestByTicketIdAndType(Long ticketId, int refundType) {
        return Optional.ofNullable(refunds.selectOne(Wrappers.<TicketRefundPO>lambdaQuery().
                eq(TicketRefundPO::getTicketId, ticketId).
                eq(TicketRefundPO::getRefundType, refundType).
                orderByDesc(TicketRefundPO::getId).
                last("LIMIT 1"))).map(this::toDomain);
    }

    @Override
    public List<TicketRefund> findDue(LocalDateTime now, int limit) {
        return refunds.selectList(Wrappers.<TicketRefundPO>lambdaQuery().
                        eq(TicketRefundPO::getStatus, TicketRefund.STATUS_PROCESSING).
                        le(TicketRefundPO::getNextAttemptAt, now).
                        orderByAsc(TicketRefundPO::getNextAttemptAt).
                        orderByAsc(TicketRefundPO::getId).
                        last("LIMIT " + Math.max(1, limit))).
                stream().
                map(this::toDomain).
                toList();
    }

    @Override
    public int markSuccess(Long id, LocalDateTime completedAt) {
        return refunds.markSuccess(id, completedAt);
    }

    @Override
    public int markFailed(Long id, String failReason, LocalDateTime completedAt) {
        return refunds.markFailed(id, truncate(failReason), completedAt);
    }

    @Override
    public int markRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason) {
        return refunds.markRetry(id, retryCount, nextAttemptAt, truncate(failReason));
    }

    private String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 255 ? value.substring(0, 255) : value;
    }

    private TicketRefund toDomain(TicketRefundPO po) {
        return new TicketRefund(po.getId(), po.getRefundNo(), po.getRefundType(), po.getTicketId(),
                po.getTicketCode(), po.getOrderNumber(), po.getUserId(), po.getPaidAmount(), po.getFeeAmount(),
                po.getRefundAmount(), po.getFeeRate(), po.getStatus(), po.getReason(), po.getFailReason(),
                po.getRetryCount(), po.getNextAttemptAt(), po.getCompletedAt(), po.getCreateTime());
    }
}
