package com.ticket.api.order.enums;

/**
 * 订单状态。与参考实现保持一致：1 未支付、2 已取消、3 已支付、4 已退款。
 * 合法流转：1→2（取消/超时）、1→3（支付成功）、3→4（退款成功）。
 */
public enum OrderStatus {

    NO_PAY(1, "待支付"),
    CANCEL(2, "已取消"),
    PAID(3, "已支付"),
    REFUNDED(4, "已退款");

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

    public static OrderStatus of(int code) {
        for (OrderStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知订单状态：" + code);
    }
}
