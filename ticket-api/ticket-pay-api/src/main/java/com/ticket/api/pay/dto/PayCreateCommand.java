package com.ticket.api.pay.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

/**
 * 创建支付单命令。字段级约束在入口 {@code @Valid} 校验，应用服务不再重复判空。
 */
public record PayCreateCommand(
        @NotBlank(message = "订单号不能为空") String orderNumber,
        @NotNull(message = "用户ID不能为空") Long userId,
        @NotNull(message = "支付金额不能为空")
        @Positive(message = "支付金额必须大于 0") BigDecimal amount,
        String subject
) {
}
