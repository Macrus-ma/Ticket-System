package com.ticket.api.ticket.dto;

import java.math.BigDecimal;

/**
 * 退票试算结果（内部接口）：不冻结票，只返回当前时间点的费用与实退金额。
 */
public record TicketRefundQuoteDTO(
        BigDecimal feeRate,
        BigDecimal feeAmount,
        BigDecimal refundAmount
) {
}
