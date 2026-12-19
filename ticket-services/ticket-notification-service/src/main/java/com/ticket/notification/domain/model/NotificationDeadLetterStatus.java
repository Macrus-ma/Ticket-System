package com.ticket.notification.domain.model;

/**
 * 死信处理状态。重放只代表消息已重新发布到主队列，消费结果仍以主队列重试后的结果为准。
 */
public enum NotificationDeadLetterStatus {

    PENDING(0),
    REPLAYED(1);

    private final int code;

    NotificationDeadLetterStatus(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static NotificationDeadLetterStatus fromCode(Integer code) {
        return code != null && code == REPLAYED.code ? REPLAYED : PENDING;
    }
}
