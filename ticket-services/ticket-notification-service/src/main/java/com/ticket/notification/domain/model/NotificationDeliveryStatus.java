package com.ticket.notification.domain.model;

/**
 * 站外投递状态。失败后先保留待投递并按退避重试，达到最大次数才进入终态失败。
 */
public enum NotificationDeliveryStatus {

    PENDING(0),
    SENT(1),
    FAILED(2),
    CANCELLED(3);

    private final int code;

    NotificationDeliveryStatus(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static NotificationDeliveryStatus fromCode(Integer code) {
        if (code == null) {
            return PENDING;
        }
        for (NotificationDeliveryStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        return PENDING;
    }
}
