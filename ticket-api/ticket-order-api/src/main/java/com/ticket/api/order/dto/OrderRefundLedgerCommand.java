package com.ticket.api.order.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 票务服务在票级退款成功后写入订单退款台账的命令。
 * ticketRefundNo 是幂等键：票务重试时重复提交只会记一次，订单累计退款金额/张数与状态以台账为准。
 */
public record OrderRefundLedgerCommand(
        @NotBlank(message = "订单号不能为空") String orderNumber,
        @NotBlank(message = "票务退款单号不能为空")
        @Size(max = 64) String ticketRefundNo,
        @NotNull(message = "电子票ID不能为空") Long ticketId,
        @NotBlank(message = "票码不能为空") String ticketCode,
        @NotNull(message = "退款金额不能为空")
        @DecimalMin(value = "0.01", message = "退款金额必须大于 0") BigDecimal refundAmount,
        @NotNull(message = "手续费不能为空")
        @DecimalMin(value = "0.00", message = "手续费不能为负") BigDecimal feeAmount,
        LocalDateTime refundedAt
) {
}
