package com.ticket.order.domain.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单退款台账：每成功一张票的退款记一行，ticketRefundNo 唯一，供补偿重试幂等。
 */
public record OrderRefundLedger(
        Long id,
        String orderNumber,
        String ticketRefundNo,
        Long ticketId,
        String ticketCode,
        BigDecimal refundAmount,
        BigDecimal feeAmount,
        LocalDateTime refundedAt,
        LocalDateTime createTime
) {
}
