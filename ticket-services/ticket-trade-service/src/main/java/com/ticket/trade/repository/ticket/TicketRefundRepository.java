package com.ticket.trade.repository.ticket;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.trade.entity.ticket.TicketRefund;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 电子票退款申请与重试任务仓储。
 */
public interface TicketRefundRepository extends IService<TicketRefund> {

    Optional<TicketRefund> findByRefundNo(String refundNo);

    Optional<TicketRefund> findByOrderNumberAndType(String orderNumber, int refundType);

    Optional<TicketRefund> findLatestByTicketIdAndType(Long ticketId, int refundType);

    List<TicketRefund> findDue(LocalDateTime now, int limit);

    int markSuccess(Long id, LocalDateTime completedAt);

    int markFailed(Long id, String failReason, LocalDateTime completedAt);

    int markRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason);
}
