package com.ticket.order.domain.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单退款台账：每成功一张票的退款/改签补款/改签退差记一行，ticketRefundNo 作为业务号唯一，供补偿重试幂等。
 */
public record OrderRefundLedger(
        Long id,
        String orderNumber,
        String ticketRefundNo,
        String ledgerType,
        Long ticketId,
        String ticketCode,
        BigDecimal refundAmount,
        BigDecimal feeAmount,
        LocalDateTime refundedAt,
        LocalDateTime createTime
) {

    public static final String TYPE_TICKET_REFUND = "TICKET_REFUND";
    public static final String TYPE_CHANGE_SUPPLEMENT = "CHANGE_SUPPLEMENT";
    public static final String TYPE_CHANGE_REFUND = "CHANGE_REFUND";
}
