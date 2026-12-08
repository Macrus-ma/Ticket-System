package com.ticket.pay.interfaces.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 创建支付请求。channel 为空时使用配置的默认渠道（MOCK）。
 */
public record CreatePaymentRequest(
        @NotBlank(message = "订单号不能为空") String orderNumber,
        String channel
) {
}
