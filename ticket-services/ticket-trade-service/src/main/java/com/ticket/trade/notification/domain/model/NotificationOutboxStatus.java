package com.ticket.trade.notification.domain.model;

/**
 * 通知发件箱状态。只区分待投递和已投递；投递失败保留在待投递状态并退避重试，避免通知静默丢失。
 */
public enum NotificationOutboxStatus {

    PENDING(0),
    SENT(1);

    private final int code;

    NotificationOutboxStatus(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static NotificationOutboxStatus fromCode(Integer code) {
        return code != null && code == SENT.code ? SENT : PENDING;
    }
}
