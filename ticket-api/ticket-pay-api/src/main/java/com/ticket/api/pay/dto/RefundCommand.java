package com.ticket.api.pay.dto;

import jakarta.validation.constraints.NotBlank;

import java.math.BigDecimal;

/**
 * 退款命令。amount 为空表示按支付单全额退款，因此这里只约束 orderNumber；
 * 「金额必须大于 0 且不超过支付金额」是与支付单相关的业务规则，由应用服务校验。
 */
public record RefundCommand(
        @NotBlank(message = "退款订单号不能为空") String orderNumber,
        BigDecimal amount,
        String reason
) {
}
