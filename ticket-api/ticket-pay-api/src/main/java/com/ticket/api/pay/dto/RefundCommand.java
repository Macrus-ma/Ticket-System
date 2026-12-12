package com.ticket.api.pay.dto;

import java.math.BigDecimal;

/**
 * 退款命令。
 */
public record RefundCommand(
        String orderNumber,
        BigDecimal amount,
        String reason
) {
}
