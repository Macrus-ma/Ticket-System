package com.ticket.trade.service.impl.notification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.api.notification.event.NotificationEventType;
import com.ticket.api.notification.event.TicketAutoRefundFailedPayload;
import com.ticket.api.notification.event.TicketAutoRefundedPayload;
import com.ticket.api.notification.event.TicketChangedPayload;
import com.ticket.api.notification.event.TicketIssuedPayload;
import com.ticket.api.notification.event.TicketRefundedPayload;
import com.ticket.api.ticket.event.OrderPaidEvent;
import com.ticket.trade.entity.notification.NotificationOutboxEvent;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.entity.ticket.TicketChange;
import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.enums.notification.NotificationOutboxStatus;
import com.ticket.trade.repository.notification.NotificationOutboxRepository;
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

    private final NotificationOutboxRepository notificationOutboxRepository;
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
        String eventId = NotificationEventType.TICKET_REFUNDED.name() + ":" + refund.getRefundNo();
        TicketRefundedPayload payload = new TicketRefundedPayload(
                refund.getRefundNo(),
                refund.getTicketCode(),
                ticket.getProgramTitle(),
                ticket.getShowTime(),
                ticket.getCategoryName(),
                refund.getPaidAmount(),
                refund.getFeeAmount(),
                refund.getRefundAmount(),
                refund.getReason(),
                occurredAt);
        NotificationEvent notification = new NotificationEvent(
                eventId,
                NotificationEventType.TICKET_REFUNDED,
                refund.getUserId(),
                refund.getOrderNumber(),
                occurredAt,
                objectMapper.valueToTree(payload));
        appendIfAbsent(notification);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendTicketChanged(TicketChange change, Ticket changedTicket, LocalDateTime occurredAt) {
        String eventId = NotificationEventType.TICKET_CHANGED.name() + ":" + change.getChangeNo();
        TicketChangedPayload payload = new TicketChangedPayload(
                change.getChangeNo(),
                change.getTicketCode(),
                changedTicket.getProgramTitle(),
                changedTicket.getVenueName(),
                change.getFromShowTime(),
                change.getToShowTime(),
                change.getFromCategoryName(),
                change.getToCategoryName(),
                change.getFromSeatInfo(),
                change.getToSeatInfo(),
                occurredAt);
        NotificationEvent notification = new NotificationEvent(
                eventId,
                NotificationEventType.TICKET_CHANGED,
                change.getUserId(),
                change.getOrderNumber(),
                occurredAt,
                objectMapper.valueToTree(payload));
        appendIfAbsent(notification);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendTicketAutoRefunded(TicketRefund refund, LocalDateTime occurredAt) {
        String eventId = NotificationEventType.TICKET_AUTO_REFUNDED.name() + ":" + refund.getRefundNo();
        TicketAutoRefundedPayload payload = new TicketAutoRefundedPayload(
                refund.getRefundNo(),
                refund.getRefundAmount(),
                refund.getReason(),
                occurredAt);
        NotificationEvent notification = new NotificationEvent(
                eventId,
                NotificationEventType.TICKET_AUTO_REFUNDED,
                refund.getUserId(),
                refund.getOrderNumber(),
                occurredAt,
                objectMapper.valueToTree(payload));
        appendIfAbsent(notification);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendTicketAutoRefundFailed(TicketRefund refund, String failReason, LocalDateTime occurredAt) {
        String eventId = NotificationEventType.TICKET_AUTO_REFUND_FAILED.name() + ":" + refund.getRefundNo();
        TicketAutoRefundFailedPayload payload = new TicketAutoRefundFailedPayload(
                refund.getRefundNo(),
                refund.getRefundAmount(),
                refund.getReason(),
                failReason,
                occurredAt);
        NotificationEvent notification = new NotificationEvent(
                eventId,
                NotificationEventType.TICKET_AUTO_REFUND_FAILED,
                refund.getUserId(),
                refund.getOrderNumber(),
                occurredAt,
                objectMapper.valueToTree(payload));
        appendIfAbsent(notification);
    }

    private void appendIfAbsent(NotificationEvent event) {
        if (notificationOutboxRepository.existsByEventId(event.eventId())) {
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
        notificationOutboxRepository.save(NotificationOutboxEvent.builder().
                eventId(event.eventId()).
                eventType(event.type().name()).
                userId(event.userId()).
                orderNumber(event.orderNumber()).
                messageJson(messageJson).
                status(NotificationOutboxStatus.PENDING).
                attempts(0).
                nextRetryAt(now).
                createTime(now).
                build());
    }
}
