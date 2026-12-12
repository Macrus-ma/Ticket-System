package com.ticket.pay.interfaces.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/**
 * MOCK 渠道支付回调请求，仅用于本地演示。
 */
public record MockCallbackRequest(
        @NotBlank(message = "outOrderNo 不能为空") String outOrderNo,
        String tradeNumber,
        @NotNull(message = "回调金额不能为空")
        @DecimalMin(value = "0.01", message = "回调金额必须大于 0") BigDecimal amount
) {
}
