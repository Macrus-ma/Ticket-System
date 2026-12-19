package com.ticket.notification.domain.model;

/**
 * 通知管理审计记录的操作类型。
 */
public enum NotificationAuditAction {
    DEAD_LETTER_REPLAY,
    FAILED_DELIVERY_RETRY,
    PREFERENCE_UPDATE
}
