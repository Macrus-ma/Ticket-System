package com.ticket.trade.notification.application.support;

/**
 * 通知 Outbox 已中继事件的不可变保留期快照。
 */
public record NotificationOutboxRetentionSettings(int sentDays) {

    public NotificationOutboxRetentionSettings {
        sentDays = Math.max(1, sentDays);
    }
}
