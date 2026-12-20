package com.ticket.api.ticket.dto;

import java.math.BigDecimal;

/**
 * 按票退票结果（内部接口）。状态描述用于 Agent 直接转述。
 */
public record TicketRefundResultDTO(
        String refundNo,
        String ticketCode,
        BigDecimal paidAmount,
        BigDecimal feeAmount,
        BigDecimal refundAmount,
        BigDecimal feeRate,
        Integer status,
        String statusDescription,
        String failReason
) {
}
