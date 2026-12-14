package com.ticket.api.pay.dto;

import jakarta.validation.constraints.NotBlank;

import java.math.BigDecimal;

/**
 * 仅支持整单退款。amount 可省略，指定时必须等于支付金额。
 */
public record RefundCommand(
        @NotBlank(message = "退款订单号不能为空") String orderNumber,
        BigDecimal amount,
        String reason
) {
}
