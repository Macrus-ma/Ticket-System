package com.ticket.trade.service.impl.ticket;

import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.repository.ticket.TicketRefundRepository;
import com.ticket.trade.service.impl.notification.NotificationOutboxService;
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

    private final TicketRefundRepository ticketRefundRepository;
    private final QuotaReservationService quotaReservationService;
    private final NotificationOutboxService notificationOutboxService;

    @Transactional(rollbackFor = Exception.class)
    public boolean completeSuccess(TicketRefund refund, LocalDateTime now) {
        if (ticketRefundRepository.markSuccess(refund.getId(), now) == 0) {
            return false;
        }
        quotaReservationService.releaseHeld(refund.getOrderNumber());
        notificationOutboxService.appendTicketAutoRefunded(refund, now);
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean completeFailure(TicketRefund refund, String failReason, LocalDateTime now) {
        if (ticketRefundRepository.markFailed(refund.getId(), failReason, now) == 0) {
            return false;
        }
        notificationOutboxService.appendTicketAutoRefundFailed(refund, failReason, now);
        return true;
    }
}
