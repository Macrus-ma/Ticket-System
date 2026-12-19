package com.ticket.trade.notification.domain.model;

import java.time.LocalDateTime;

/**
 * 通知发件箱事件。messageJson 是已经序列化好的完整消息体，relay 不再拼装业务字段。
 */
public record NotificationOutboxEvent(
        Long id,
        String eventId,
        String eventType,
        Long userId,
        String orderNumber,
        String messageJson,
        NotificationOutboxStatus status,
        int attempts,
        LocalDateTime nextRetryAt,
        String claimToken,
        String lastError,
        LocalDateTime createTime,
        LocalDateTime sentAt
) {
}
