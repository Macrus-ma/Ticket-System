package com.ticket.pay.interfaces.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;

import java.math.BigDecimal;

/**
 * 整单退票请求。amount 可省略，指定时必须等于支付金额。
 */
public record RefundRequest(
        @NotBlank(message = "订单号不能为空") String orderNumber,
        @DecimalMin(value = "0.01", message = "退款金额必须大于 0") BigDecimal amount,
        String reason
) {
}
