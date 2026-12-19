package com.ticket.notification.interfaces.dto;

/**
 * 通知数据保留清理预览响应。
 */
public record NotificationRetentionPreviewResponse(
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
