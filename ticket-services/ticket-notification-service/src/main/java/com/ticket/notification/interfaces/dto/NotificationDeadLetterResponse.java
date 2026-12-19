package com.ticket.notification.interfaces.dto;

import com.ticket.notification.domain.model.NotificationDeadLetterStatus;

import java.time.LocalDateTime;

/**
 * 通知死信展示数据。原始消息体只在服务端保留，管理页主要展示定位和错误信息。
 */
public record NotificationDeadLetterResponse(
        Long id,
        String eventId,
        String eventType,
        String orderNumber,
        Long userId,
        String errorMessage,
        int attempts,
        NotificationDeadLetterStatus status,
        int replayCount,
        LocalDateTime lastReplayedAt,
        LocalDateTime createTime
) {
}
