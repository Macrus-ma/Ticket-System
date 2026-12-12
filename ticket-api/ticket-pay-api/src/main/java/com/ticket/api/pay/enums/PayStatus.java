package com.ticket.api.pay.enums;

/**
 * 支付单状态：1 待支付、2 已关闭、3 已支付、4 已退款。
 */
public enum PayStatus {

    NO_PAY(1, "待支付"),
    CLOSED(2, "已关闭"),
    PAID(3, "已支付"),
    REFUNDED(4, "已退款");

    private final int code;
    private final String description;

    PayStatus(int code, String description) {
        this.code = code;
        this.description = description;
    }

    public int getCode() {
        return code;
    }

    public String getDescription() {
        return description;
    }
}
