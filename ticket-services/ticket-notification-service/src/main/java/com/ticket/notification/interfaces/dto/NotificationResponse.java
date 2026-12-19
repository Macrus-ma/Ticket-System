package com.ticket.notification.interfaces.dto;

import com.ticket.api.notification.event.NotificationEventType;

import java.time.LocalDateTime;

/**
 * 站内信展示数据。
 */
public record NotificationResponse(
        Long id,
        NotificationEventType type,
        String title,
        String content,
        String orderNumber,
        boolean read,
        LocalDateTime occurredAt,
        LocalDateTime readAt,
        LocalDateTime createTime
) {
}
