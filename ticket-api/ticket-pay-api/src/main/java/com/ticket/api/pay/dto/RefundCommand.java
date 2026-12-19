package com.ticket.api.pay.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 退款命令。refundRequestNo 为空表示旧的整单退款（amount 可省略，指定时必须等于支付金额）；
 * 非空表示票务服务发起的按票退款，amount 为本次退款额，refundRequestNo 全局唯一且是支付侧幂等键。
 * bizType/bizNo 是可选业务标识（如改签补款、改签退差），用于台账与告警定位，不影响旧调用方。
 */
public record RefundCommand(
        @NotBlank(message = "退款订单号不能为空") String orderNumber,
        BigDecimal amount,
        String reason,
        @Size(max = 64, message = "退款请求号长度不能超过 64") String refundRequestNo,
        @Size(max = 20, message = "退款业务类型长度不能超过 20") String bizType,
        @Size(max = 64, message = "退款业务单号长度不能超过 64") String bizNo
) {

    public RefundCommand(String orderNumber, BigDecimal amount, String reason) {
        this(orderNumber, amount, reason, null, null, null);
    }

    public RefundCommand(String orderNumber, BigDecimal amount, String reason, String refundRequestNo) {
        this(orderNumber, amount, reason, refundRequestNo, null, null);
    }
}
