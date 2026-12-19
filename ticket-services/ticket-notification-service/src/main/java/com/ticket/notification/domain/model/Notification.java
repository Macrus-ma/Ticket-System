package com.ticket.notification.domain.model;

import com.ticket.api.notification.event.NotificationEventType;

import java.time.LocalDateTime;

/**
 * 用户站内通知。eventId 全局唯一，是消息重复投递时的幂等键；readAt 为空表示未读。
 */
public record Notification(
        Long id,
        String eventId,
        Long userId,
        NotificationEventType type,
        String title,
        String content,
        String orderNumber,
        String bizNo,
        LocalDateTime occurredAt,
        LocalDateTime readAt,
        LocalDateTime createTime
) {

    public boolean isRead() {
        return readAt != null;
    }
}
