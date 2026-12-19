package com.ticket.notification.application;

/**
 * 通知数据保留清理结果，只包含本次实际删除的数量。
 */
public record NotificationRetentionCleanupResult(
        long deletedReadNotifications,
        long deletedSentDeliveries,
        long deletedCancelledDeliveries,
        long deletedReplayedDeadLetters,
        long deletedAudits
) {
}
