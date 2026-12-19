package com.ticket.notification.application.support;

/**
 * 通知数据保留期的不可变快照。
 */
public record NotificationRetentionSettings(
        int readNotificationDays,
        int deliveryDays,
        int replayedDeadLetterDays,
        int auditDays
) {

    public NotificationRetentionSettings {
        readNotificationDays = Math.max(1, readNotificationDays);
        deliveryDays = Math.max(1, deliveryDays);
        replayedDeadLetterDays = Math.max(1, replayedDeadLetterDays);
        auditDays = Math.max(1, auditDays);
    }
}
