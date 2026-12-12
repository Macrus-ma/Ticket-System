package com.ticket.api.program.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 释放库存请求（取消订单/超时关单/退款时调用）。
 * <p>字段级约束在这里声明，服务端入口用 {@code @Valid} 触发。</p>
 */
public record StockReleaseRequest(
        @NotNull(message = "节目ID不能为空") Long programId,
        @NotNull(message = "票档ID不能为空") Long categoryId,
        @NotNull(message = "购票数量不能为空")
        @Min(value = 1, message = "单次购票数量必须在 1~6 之间")
        @Max(value = 6, message = "单次购票数量必须在 1~6 之间") Integer quantity,
        @NotBlank(message = "订单号不能为空") String orderNumber
) {
}
