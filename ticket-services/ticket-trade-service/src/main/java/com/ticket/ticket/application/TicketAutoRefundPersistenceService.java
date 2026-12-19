package com.ticket.ticket.application;

import com.ticket.ticket.domain.model.TicketRefund;
import com.ticket.ticket.domain.repository.TicketRefundRepository;
import com.ticket.trade.notification.application.NotificationOutboxService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 自动退款结果与通知 Outbox 的本地事务边界。
 * 状态更新成功后才追加事件；重复推进同一退款任务时不会重复发通知。
 */
@Service
@RequiredArgsConstructor
public class TicketAutoRefundPersistenceService {

    private final TicketRefundRepository refunds;
    private final QuotaReservationService quotaReservationService;
    private final NotificationOutboxService notificationOutbox;

    @Transactional(rollbackFor = Exception.class)
    public boolean completeSuccess(TicketRefund refund, LocalDateTime now) {
        if (refunds.markSuccess(refund.id(), now) == 0) {
            return false;
        }
        quotaReservationService.releaseHeld(refund.orderNumber());
        notificationOutbox.appendTicketAutoRefunded(refund, now);
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean completeFailure(TicketRefund refund, String failReason, LocalDateTime now) {
        if (refunds.markFailed(refund.id(), failReason, now) == 0) {
            return false;
        }
        notificationOutbox.appendTicketAutoRefundFailed(refund, failReason, now);
        return true;
    }
}
