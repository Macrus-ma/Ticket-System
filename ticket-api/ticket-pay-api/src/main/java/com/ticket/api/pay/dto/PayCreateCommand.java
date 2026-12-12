package com.ticket.api.pay.dto;

import java.math.BigDecimal;

/**
 * 创建支付单命令。
 */
public record PayCreateCommand(
        String orderNumber,
        Long userId,
        BigDecimal amount,
        String subject
) {
}
