package com.ticket.notification.interfaces.dto;

import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.model.NotificationDeliveryStatus;

import java.time.LocalDateTime;

/**
 * 管理端查看失败站外投递的响应。包含渠道快照与错误信息，便于判断是重试还是修复渠道配置。
 */
public record NotificationDeliveryResponse(
        Long id,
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
