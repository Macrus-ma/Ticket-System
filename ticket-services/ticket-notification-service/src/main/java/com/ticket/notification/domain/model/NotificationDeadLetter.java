package com.ticket.notification.domain.model;

import java.time.LocalDateTime;

/**
 * 消费死信：保存原始消息体和最后一次消费错误，管理端可据此排查并重新投递。
 */
public record NotificationDeadLetter(
        Long id,
        String eventId,
        String eventType,
        String orderNumber,
        Long userId,
        String messageJson,
        String errorMessage,
        int attempts,
        NotificationDeadLetterStatus status,
        int replayCount,
        LocalDateTime lastReplayedAt,
        LocalDateTime createTime
) {
}
