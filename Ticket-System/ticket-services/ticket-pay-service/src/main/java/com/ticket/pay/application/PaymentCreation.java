package com.ticket.pay.application;

import com.ticket.pay.domain.model.PayBill;

/**
 * 创建支付的结果：支付单 + 渠道收银台地址。
 * payUrl 不落库（渠道可能随时变化），每次创建时现取。
 */
public record PaymentCreation(
        PayBill payBill,
        String payUrl
) {
}
