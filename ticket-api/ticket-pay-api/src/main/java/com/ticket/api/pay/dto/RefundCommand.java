package com.ticket.api.pay.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 退款命令。refundRequestNo 为空表示旧的整单退款（amount 可省略，指定时必须等于支付金额）；
 * 非空表示票务服务发起的按票退款，amount 为本次退款额，refundRequestNo 全局唯一且是支付侧幂等键。
 */
public record RefundCommand(
        @NotBlank(message = "退款订单号不能为空") String orderNumber,
        BigDecimal amount,
        String reason,
        @Size(max = 64, message = "退款请求号长度不能超过 64") String refundRequestNo
) {

    public RefundCommand(String orderNumber, BigDecimal amount, String reason) {
        this(orderNumber, amount, reason, null);
    }
}
