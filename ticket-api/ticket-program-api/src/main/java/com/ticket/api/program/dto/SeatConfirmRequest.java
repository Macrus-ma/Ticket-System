package com.ticket.api.program.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 座位确认请求：订单支付成功后，把该订单锁定的座位从“锁定”迁移到“已售”。
 * <p>字段级约束在这里声明，服务端入口用 {@code @Valid} 触发。</p>
 */
public record SeatConfirmRequest(
        @NotBlank(message = "订单号不能为空") String orderNumber
) {
}
