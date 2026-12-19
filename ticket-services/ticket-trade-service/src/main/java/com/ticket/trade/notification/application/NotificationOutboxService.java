package com.ticket.trade.notification.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.api.notification.event.NotificationEventType;
import com.ticket.api.notification.event.TicketIssuedPayload;
import com.ticket.api.ticket.event.OrderPaidEvent;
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
        if (outbox.existsByEventId(eventId)) {
            return;
        }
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
        append(notification);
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
