package com.ticket.api.pay.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 创建改签差价支付单命令。outOrderNo 由支付服务按 changeNo 与订单基因确定性生成，
 * channel 为空时沿用原订单支付渠道，调用方不能自定义支付单号。
 */
public record ChangePayCreateCommand(
        @NotBlank(message = "订单号不能为空") String orderNumber,
        @NotBlank(message = "改签单号不能为空")
        @Size(max = 32, message = "改签单号长度不能超过 32") String changeNo,
        @NotNull(message = "用户ID不能为空") Long userId,
        @NotNull(message = "补款金额不能为空")
        @DecimalMin(value = "0.01", message = "补款金额必须大于 0") BigDecimal amount,
        String channel,
        String subject
) {
}
