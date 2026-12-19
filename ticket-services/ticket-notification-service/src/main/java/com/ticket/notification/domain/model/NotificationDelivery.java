package com.ticket.notification.domain.model;

import com.ticket.notification.domain.channel.DeliveryChannel;

import java.time.LocalDateTime;

/**
 * 站外通知投递任务。eventId + channel 唯一，重复事件不会重复发邮件/短信。
 */
public record NotificationDelivery(
        Long id,
        Long notificationId,
        String eventId,
        Long userId,
        DeliveryChannel channel,
        String recipient,
        String title,
        String content,
        NotificationDeliveryStatus status,
        int attempts,
        LocalDateTime nextRetryAt,
        String lastError,
        LocalDateTime sentAt,
        LocalDateTime createTime
) {
}
