package com.ticket.trade.dto.notification;

/**
 * 通知 Outbox 保留清理预览：保留期与已过期已中继事件数量。
 */
public record NotificationOutboxRetentionPreview(int sentDays, long sentEvents) {
}
