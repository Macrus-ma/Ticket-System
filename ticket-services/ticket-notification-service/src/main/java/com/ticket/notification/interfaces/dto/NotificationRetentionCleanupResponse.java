package com.ticket.notification.interfaces.dto;

/**
 * 通知数据保留清理结果响应。
 */
public record NotificationRetentionCleanupResponse(
        long deletedReadNotifications,
        long deletedSentDeliveries,
        long deletedCancelledDeliveries,
        long deletedReplayedDeadLetters,
        long deletedAudits
) {
}
