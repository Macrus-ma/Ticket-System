package com.ticket.ticket.infrastructure.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.ticket.domain.model.TicketChange;
import com.ticket.ticket.domain.repository.TicketChangeRepository;
import com.ticket.ticket.infrastructure.persistence.mapper.TicketChangeMapper;
import com.ticket.ticket.infrastructure.persistence.po.TicketChangePO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class TicketChangeRepositoryImpl implements TicketChangeRepository {

    private final TicketChangeMapper changes;

    @Override
    public void insert(TicketChange change) {
        TicketChangePO po = new TicketChangePO();
        po.setId(change.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : change.id());
        po.setChangeNo(change.changeNo());
        po.setTicketId(change.ticketId());
        po.setTicketCode(change.ticketCode());
        po.setOrderNumber(change.orderNumber());
        po.setUserId(change.userId());
        po.setProgramId(change.programId());
        po.setFromShowTimeId(change.fromShowTimeId());
        po.setToShowTimeId(change.toShowTimeId());
        po.setFromCategoryId(change.fromCategoryId());
        po.setToCategoryId(change.toCategoryId());
        po.setFromCategoryName(nullToEmpty(change.fromCategoryName()));
        po.setToCategoryName(nullToEmpty(change.toCategoryName()));
        po.setFromShowTime(change.fromShowTime());
        po.setToShowTime(change.toShowTime());
        po.setFromSeatNo(change.fromSeatNo());
        po.setToSeatNo(change.toSeatNo());
        po.setFromSeatInfo(nullToEmpty(change.fromSeatInfo()));
        po.setToSeatInfo(nullToEmpty(change.toSeatInfo()));
        po.setFromPrice(change.fromPrice() == null ? BigDecimal.ZERO : change.fromPrice());
        po.setToPrice(change.toPrice() == null ? BigDecimal.ZERO : change.toPrice());
        po.setPriceDiff(change.priceDiff() == null ? BigDecimal.ZERO : change.priceDiff());
        po.setPayChannel(nullToEmpty(change.payChannel()));
        po.setPayBillNo(change.payBillNo());
        po.setPayExpireAt(change.payExpireAt());
        po.setPaidTime(change.paidTime());
        po.setRefundRequestNo(change.refundRequestNo());
        po.setRefundPurpose(nullToEmpty(change.refundPurpose()));
        po.setRefundStatus(change.refundStatus() == null ? TicketChange.REFUND_STATUS_NONE : change.refundStatus());
        po.setRefundFailReason(nullToEmpty(change.refundFailReason()));
        po.setStatus(change.status());
        po.setFailReason(nullToEmpty(change.failReason()));
        po.setRetryCount(change.retryCount() == null ? 0 : change.retryCount());
        po.setNextAttemptAt(change.nextAttemptAt() == null ? LocalDateTime.now() : change.nextAttemptAt());
        po.setCompletedAt(change.completedAt());
        po.setCreateTime(change.createTime() == null ? LocalDateTime.now() : change.createTime());
        changes.insert(po);
    }

    @Override
    public Optional<TicketChange> findByChangeNo(String changeNo) {
        return Optional.ofNullable(changes.selectOne(Wrappers.<TicketChangePO>lambdaQuery().
                eq(TicketChangePO::getChangeNo, changeNo))).map(this::toDomain);
    }

    @Override
    public Optional<TicketChange> findLatestByTicketId(Long ticketId) {
        return Optional.ofNullable(changes.selectOne(Wrappers.<TicketChangePO>lambdaQuery().
                eq(TicketChangePO::getTicketId, ticketId).
                orderByDesc(TicketChangePO::getId).
                last("LIMIT 1"))).map(this::toDomain);
    }

    @Override
    public List<TicketChange> findDue(LocalDateTime now, int limit) {
        return changes.selectList(Wrappers.<TicketChangePO>lambdaQuery().
                        eq(TicketChangePO::getStatus, TicketChange.STATUS_PROCESSING).
                        le(TicketChangePO::getNextAttemptAt, now).
                        orderByAsc(TicketChangePO::getNextAttemptAt, TicketChangePO::getId).
                        last("LIMIT " + Math.max(1, limit))).
                stream().
                map(this::toDomain).
                toList();
    }

    @Override
    public List<TicketChange> findPendingPay(LocalDateTime now, int limit) {
        return changes.selectList(Wrappers.<TicketChangePO>lambdaQuery().
                        eq(TicketChangePO::getStatus, TicketChange.STATUS_PENDING_PAY).
                        le(TicketChangePO::getNextAttemptAt, now).
                        orderByAsc(TicketChangePO::getNextAttemptAt, TicketChangePO::getId).
                        last("LIMIT " + Math.max(1, limit))).
                stream().
                map(this::toDomain).
                toList();
    }

    @Override
    public List<TicketChange> findRefundDue(LocalDateTime now, int limit) {
        return changes.selectList(Wrappers.<TicketChangePO>lambdaQuery().
                        le(TicketChangePO::getNextAttemptAt, now).
                        and(wrapper -> wrapper.
                                eq(TicketChangePO::getRefundStatus, TicketChange.REFUND_STATUS_PROCESSING).
                                or(inner -> inner.
                                        eq(TicketChangePO::getRefundStatus, TicketChange.REFUND_STATUS_NONE).
                                        and(none -> none.
                                                nested(status2 -> status2.
                                                        eq(TicketChangePO::getStatus, TicketChange.STATUS_SUCCESS).
                                                        lt(TicketChangePO::getPriceDiff, BigDecimal.ZERO)).
                                                or(status3 -> status3.
                                                        eq(TicketChangePO::getStatus, TicketChange.STATUS_FAILED).
                                                        isNotNull(TicketChangePO::getPayBillNo).
                                                        ne(TicketChangePO::getPayBillNo, ""))))).
                        orderByAsc(TicketChangePO::getNextAttemptAt, TicketChangePO::getId).
                        last("LIMIT " + Math.max(1, limit))).
                stream().
                map(this::toDomain).
                toList();
    }

    @Override
    public int markSuccess(Long id, LocalDateTime completedAt) {
        return changes.markSuccess(id, completedAt);
    }

    @Override
    public int markFailed(Long id, String failReason, LocalDateTime completedAt) {
        return changes.markFailed(id, truncate(failReason), completedAt);
    }

    @Override
    public int markRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason) {
        return changes.markRetry(id, retryCount, nextAttemptAt, truncate(failReason));
    }

    @Override
    public int updateToSeatInfo(Long id, String toSeatInfo) {
        return changes.updateToSeatInfo(id, nullToEmpty(toSeatInfo));
    }

    @Override
    public int markPendingPay(Long id, String payChannel, String payBillNo, LocalDateTime payExpireAt,
                              LocalDateTime nextAttemptAt) {
        return changes.markPendingPay(id, nullToEmpty(payChannel), payBillNo, payExpireAt, nextAttemptAt);
    }

    @Override
    public int markPaid(Long id, LocalDateTime paidTime, LocalDateTime nextAttemptAt) {
        return changes.markPaid(id, paidTime, nextAttemptAt);
    }

    @Override
    public int markPendingRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason) {
        return changes.markPendingRetry(id, retryCount, nextAttemptAt, truncate(failReason));
    }

    @Override
    public int markFailedFromPending(Long id, String failReason, LocalDateTime completedAt) {
        return changes.markFailedFromPending(id, truncate(failReason), completedAt);
    }

    @Override
    public int markRefundInitiated(Long id, String refundRequestNo, String refundPurpose,
                                   LocalDateTime nextAttemptAt) {
        return changes.markRefundInitiated(id, refundRequestNo, nullToEmpty(refundPurpose), nextAttemptAt);
    }

    @Override
    public int markRefundSuccess(Long id) {
        return changes.markRefundSuccess(id);
    }

    @Override
    public int markRefundFailed(Long id, String failReason) {
        return changes.markRefundFailed(id, truncate(failReason));
    }

    @Override
    public int markRefundRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason) {
        return changes.markRefundRetry(id, retryCount, nextAttemptAt, truncate(failReason));
    }

    @Override
    public int scheduleLateCheck(Long id, int retryCount, LocalDateTime nextAttemptAt) {
        return changes.scheduleLateCheck(id, retryCount, nextAttemptAt);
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

    private TicketChange toDomain(TicketChangePO po) {
        return new TicketChange(po.getId(), po.getChangeNo(), po.getTicketId(), po.getTicketCode(),
                po.getOrderNumber(), po.getUserId(), po.getProgramId(), po.getFromShowTimeId(),
                po.getToShowTimeId(), po.getFromCategoryId(), po.getToCategoryId(), po.getFromCategoryName(),
                po.getToCategoryName(), po.getFromShowTime(), po.getToShowTime(), po.getFromSeatNo(),
                po.getToSeatNo(), po.getFromSeatInfo(), po.getToSeatInfo(), po.getStatus(), po.getFailReason(),
                po.getRetryCount(), po.getNextAttemptAt(), po.getCompletedAt(), po.getCreateTime(),
                po.getFromPrice(), po.getToPrice(), po.getPriceDiff(), po.getPayChannel(), po.getPayBillNo(),
                po.getPayExpireAt(), po.getPaidTime(), po.getRefundRequestNo(), po.getRefundPurpose(),
                po.getRefundStatus(), po.getRefundFailReason());
    }
}
