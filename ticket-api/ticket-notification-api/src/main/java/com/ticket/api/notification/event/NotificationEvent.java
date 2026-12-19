package com.ticket.api.notification.event;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

/**
 * 通知事件消息体。eventId 是消费幂等键，生产方用业务号生成确定性值，
 * 这样同一条业务结果重复产生事件时只会落一条通知。
 */
public record NotificationEvent(
        String eventId,
        NotificationEventType type,
        Long userId,
        String orderNumber,
        LocalDateTime occurredAt,
        JsonNode payload
) {
}
