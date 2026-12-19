package com.ticket.order.application;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 改签结算写订单台账的命令：bizNo 是业务幂等键（补款用改签单号，退差用退款请求号）。
 */
public record OrderChangeLedgerCommand(
        String orderNumber,
        String bizNo,
        Long ticketId,
        String ticketCode,
        BigDecimal amount,
        LocalDateTime occurredAt
) {
}
