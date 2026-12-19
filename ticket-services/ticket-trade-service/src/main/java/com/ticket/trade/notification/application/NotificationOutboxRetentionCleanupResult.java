package com.ticket.trade.notification.application;

/**
 * 通知 Outbox 已中继事件清理结果。
 */
public record NotificationOutboxRetentionCleanupResult(long deletedSentEvents) {
}
