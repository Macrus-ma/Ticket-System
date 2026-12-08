package com.ticket.api.pay.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款单。
 */
public record RefundBillDTO(
        Long id,
        String outOrderNo,
        Long payBillId,
        BigDecimal amount,
        Integer status,
        LocalDateTime refundTime
) {
}
