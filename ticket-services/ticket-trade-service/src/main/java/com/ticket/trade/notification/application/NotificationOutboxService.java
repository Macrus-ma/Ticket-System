package com.ticket.trade.notification.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.api.notification.event.NotificationEventType;
import com.ticket.api.notification.event.TicketAutoRefundedPayload;
import com.ticket.api.notification.event.TicketAutoRefundFailedPayload;
import com.ticket.api.notification.event.TicketChangedPayload;
import com.ticket.api.notification.event.TicketIssuedPayload;
import com.ticket.api.notification.event.TicketRefundedPayload;
import com.ticket.api.ticket.event.OrderPaidEvent;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.model.TicketChange;
import com.ticket.ticket.domain.model.TicketRefund;
import com.ticket.trade.notification.domain.model.NotificationOutboxEvent;
import com.ticket.trade.notification.domain.model.NotificationOutboxStatus;
import com.ticket.trade.notification.domain.repository.NotificationOutboxRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 通知发件箱写入用例。必须在触发它的业务本地事务内调用：业务状态与事件同成同败，
 * 事务回滚时不会留下一条不存在的通知事件。eventId 由业务号生成，保证重复调用不会重复入队。
 */
@Service
@RequiredArgsConstructor
public class NotificationOutboxService {

    private final NotificationOutboxRepository outbox;
    private final ObjectMapper objectMapper;

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendTicketIssued(OrderPaidEvent event) {
        String eventId = NotificationEventType.TICKET_ISSUED.name() + ":" + event.orderNumber();
        LocalDateTime occurredAt = event.payTime() == null ? LocalDateTime.now() : event.payTime();
        TicketIssuedPayload payload = new TicketIssuedPayload(
                event.programId(),
                event.programTitle(),
                event.venueName(),
                event.showTime(),
                event.categoryName(),
                event.quantity(),
                event.totalAmount(),
                event.payTime());
        NotificationEvent notification = new NotificationEvent(
                eventId,
                NotificationEventType.TICKET_ISSUED,
                event.userId(),
                event.orderNumber(),
                occurredAt,
                objectMapper.valueToTree(payload));
        appendIfAbsent(notification);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendTicketRefunded(TicketRefund refund, Ticket ticket, LocalDateTime occurredAt) {
        String eventId = NotificationEventType.TICKET_REFUNDED.name() + ":" + refund.refundNo();
        TicketRefundedPayload payload = new TicketRefundedPayload(
                refund.refundNo(),
                refund.ticketCode(),
                ticket.programTitle(),
                ticket.showTime(),
                ticket.categoryName(),
                refund.paidAmount(),
                refund.feeAmount(),
                refund.refundAmount(),
                refund.reason(),
                occurredAt);
        NotificationEvent notification = new NotificationEvent(
                eventId,
                NotificationEventType.TICKET_REFUNDED,
                refund.userId(),
                refund.orderNumber(),
                occurredAt,
                objectMapper.valueToTree(payload));
        appendIfAbsent(notification);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendTicketChanged(TicketChange change, Ticket changedTicket, LocalDateTime occurredAt) {
        String eventId = NotificationEventType.TICKET_CHANGED.name() + ":" + change.changeNo();
        TicketChangedPayload payload = new TicketChangedPayload(
                change.changeNo(),
                change.ticketCode(),
                changedTicket.programTitle(),
                changedTicket.venueName(),
                change.fromShowTime(),
                change.toShowTime(),
                change.fromCategoryName(),
                change.toCategoryName(),
                change.fromSeatInfo(),
                change.toSeatInfo(),
                occurredAt);
        NotificationEvent notification = new NotificationEvent(
                eventId,
                NotificationEventType.TICKET_CHANGED,
                change.userId(),
                change.orderNumber(),
                occurredAt,
                objectMapper.valueToTree(payload));
        appendIfAbsent(notification);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendTicketAutoRefunded(TicketRefund refund, LocalDateTime occurredAt) {
        String eventId = NotificationEventType.TICKET_AUTO_REFUNDED.name() + ":" + refund.refundNo();
        TicketAutoRefundedPayload payload = new TicketAutoRefundedPayload(
                refund.refundNo(),
                refund.refundAmount(),
                refund.reason(),
                occurredAt);
        NotificationEvent notification = new NotificationEvent(
                eventId,
                NotificationEventType.TICKET_AUTO_REFUNDED,
                refund.userId(),
                refund.orderNumber(),
                occurredAt,
                objectMapper.valueToTree(payload));
        appendIfAbsent(notification);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendTicketAutoRefundFailed(TicketRefund refund, String failReason, LocalDateTime occurredAt) {
        String eventId = NotificationEventType.TICKET_AUTO_REFUND_FAILED.name() + ":" + refund.refundNo();
        TicketAutoRefundFailedPayload payload = new TicketAutoRefundFailedPayload(
                refund.refundNo(),
                refund.refundAmount(),
                refund.reason(),
                failReason,
                occurredAt);
        NotificationEvent notification = new NotificationEvent(
                eventId,
                NotificationEventType.TICKET_AUTO_REFUND_FAILED,
                refund.userId(),
                refund.orderNumber(),
                occurredAt,
                objectMapper.valueToTree(payload));
        appendIfAbsent(notification);
    }

    private void appendIfAbsent(NotificationEvent event) {
        if (outbox.existsByEventId(event.eventId())) {
            return;
        }
        append(event);
    }

    private void append(NotificationEvent event) {
        String messageJson;
        try {
            messageJson = objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            // 事件内容由内部确定性结构生成；序列化失败属于代码/配置错误，必须让业务事务回滚
            throw new IllegalStateException("通知事件序列化失败 eventId=" + event.eventId(), e);
        }
        LocalDateTime now = LocalDateTime.now();
        outbox.insert(new NotificationOutboxEvent(
                null,
                event.eventId(),
                event.type().name(),
                event.userId(),
                event.orderNumber(),
                messageJson,
                NotificationOutboxStatus.PENDING,
                0,
                now,
                null,
                null,
                now,
                null));
    }
}
