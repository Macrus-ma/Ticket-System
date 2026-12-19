package com.ticket.notification.application;

/**
 * 通知数据保留清理预览：保留期与当前已过期待清理数量。
 */
public record NotificationRetentionPreview(
        int readNotificationDays,
        int deliveryDays,
        int replayedDeadLetterDays,
        int auditDays,
        long readNotifications,
        long sentDeliveries,
        long cancelledDeliveries,
        long replayedDeadLetters,
        long audits
) {
}
