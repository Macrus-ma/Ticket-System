package com.ticket.notification.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.api.notification.event.TicketAutoRefundFailedPayload;
import com.ticket.api.notification.event.TicketAutoRefundedPayload;
import com.ticket.api.notification.event.TicketChangedPayload;
import com.ticket.api.notification.event.TicketIssuedPayload;
import com.ticket.api.notification.event.TicketRefundedPayload;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.notification.dto.NotificationUnreadChangedEvent;
import com.ticket.notification.entity.Notification;
import com.ticket.notification.entity.NotificationContent;
import com.ticket.notification.repository.NotificationRepository;
import com.ticket.notification.support.NotificationMetrics;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 通知事件消费用例。
 * <p>
 * 幂等键是 eventId：消费前先查、落库时再靠唯一索引兜底，因此重复投递（包括人工重放）
 * 只会在第一次真正生成站内信。解析失败等不可恢复的错误向上抛出，由监听器转入死信。
 * </p>
 */
@Service
@RequiredArgsConstructor
public class NotificationConsumeService {

    private static final Logger log = LoggerFactory.getLogger(NotificationConsumeService.class);

    private final NotificationRepository notificationRepository;
    private final NotificationMessageRenderer renderer;
    private final NotificationDeliveryService deliveryService;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher events;
    private final NotificationMetrics metrics;

    @Transactional
    public void consume(NotificationEvent event) {
        validate(event);
        if (notificationRepository.existsByEventId(event.eventId())) {
            log.debug("通知事件重复投递，已忽略 eventId={}", event.eventId());
            metrics.duplicate(event.type());
            return;
        }
        NotificationContent content = render(event);
        LocalDateTime now = LocalDateTime.now();
        Long notificationId = SnowflakeIdGenerator.getInstance().nextId();
        Notification notification = Notification.builder().
                id(notificationId).
                eventId(event.eventId()).
                userId(event.userId()).
                type(event.type()).
                title(content.title()).
                content(content.content()).
                orderNumber(event.orderNumber()).
                bizNo(content.bizNo()).
                occurredAt(event.occurredAt() == null ? now : event.occurredAt()).
                createTime(now).
                build();
        try {
            notificationRepository.save(notification);
        } catch (DuplicateKeyException e) {
            // 并发重复投递时先查后插仍可能撞唯一索引；结果与幂等命中相同，忽略即可。
            log.debug("通知事件并发重复，已忽略 eventId={}", event.eventId());
            metrics.duplicate(event.type());
            return;
        }
        deliveryService.createForEvent(event, content, notificationId, now);
        events.publishEvent(new NotificationUnreadChangedEvent(event.userId()));
        metrics.consumed(event.type());
    }

    private NotificationContent render(NotificationEvent event) {
        return switch (event.type()) {
            case TICKET_ISSUED -> renderer.ticketIssued(event.orderNumber(),
                    payload(event.payload(), TicketIssuedPayload.class));
            case TICKET_REFUNDED -> renderer.ticketRefunded(event.orderNumber(),
                    payload(event.payload(), TicketRefundedPayload.class));
            case TICKET_CHANGED -> renderer.ticketChanged(event.orderNumber(),
                    payload(event.payload(), TicketChangedPayload.class));
            case TICKET_AUTO_REFUNDED -> renderer.ticketAutoRefunded(event.orderNumber(),
                    payload(event.payload(), TicketAutoRefundedPayload.class));
            case TICKET_AUTO_REFUND_FAILED -> renderer.ticketAutoRefundFailed(event.orderNumber(),
                    payload(event.payload(), TicketAutoRefundFailedPayload.class));
        };
    }

    private <T> T payload(JsonNode node, Class<T> type) {
        if (node == null || node.isNull()) {
            throw new IllegalArgumentException("通知事件缺少 payload");
        }
        try {
            return objectMapper.treeToValue(node, type);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("通知事件 payload 无法解析为 " + type.getSimpleName(), e);
        }
    }

    private void validate(NotificationEvent event) {
        if (event == null || isBlank(event.eventId()) || event.type() == null || event.userId() == null) {
            throw new IllegalArgumentException("通知事件缺少必要字段");
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
