package com.ticket.api.order.enums;

import java.time.LocalDateTime;

/**
 * 订单状态：1 未支付、2 已取消、3 已支付、4 已退款、5 部分退款（票级售后退款中累计）。
 * 合法流转：1→2（取消/超时）、1→3（支付成功）、3→4/5（退款成功）、5→4/5（继续按票退款）。
 */
public enum OrderStatus {

    NO_PAY(1, "待支付"),
    CANCEL(2, "已取消"),
    PAID(3, "已支付"),
    REFUNDED(4, "已退款"),
    PARTIALLY_REFUNDED(5, "部分退款");

    private final int code;
    private final String description;

    OrderStatus(int code, String description) {
        this.code = code;
        this.description = description;
    }

    public int getCode() {
        return code;
    }

    public String getDescription() {
        return description;
    }

    /** 两个支付入口共用同一截止时间，兼容没有过期时间的历史订单。 */
    public static boolean canStartPayment(Integer status, LocalDateTime expireAt, LocalDateTime now) {
        return Integer.valueOf(NO_PAY.code).equals(status) && (expireAt == null || now.isBefore(expireAt));
    }

    public static OrderStatus of(int code) {
        for (OrderStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知订单状态：" + code);
    }
}
