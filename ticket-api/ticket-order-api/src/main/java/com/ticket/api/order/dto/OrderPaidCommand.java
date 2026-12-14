package com.ticket.api.order.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付成功通知（支付服务回调订单服务）。tradeNumber 用于对账。
 */
public record OrderPaidCommand(
        @NotBlank(message = "订单号不能为空") String orderNumber,
        String tradeNumber,
        @NotNull(message = "实付金额不能为空")
        @Positive(message = "实付金额必须大于 0")
        BigDecimal payAmount,
        @NotNull(message = "支付时间不能为空") LocalDateTime payTime
) {
}
