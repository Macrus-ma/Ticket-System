package com.ticket.ticket.domain.repository;

import com.ticket.ticket.domain.model.TicketRefund;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 电子票退款申请与重试任务仓储。
 */
public interface TicketRefundRepository {

    void insert(TicketRefund refund);

    Optional<TicketRefund> findByRefundNo(String refundNo);

    Optional<TicketRefund> findByOrderNumberAndType(String orderNumber, int refundType);

    Optional<TicketRefund> findLatestByTicketIdAndType(Long ticketId, int refundType);

    List<TicketRefund> findDue(LocalDateTime now, int limit);

    int markSuccess(Long id, LocalDateTime completedAt);

    int markFailed(Long id, String failReason, LocalDateTime completedAt);

    int markRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason);
}
