package com.ticket.api.notification.event;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 出票失败整单自动退款成功事件。只携带订单级退款快照，不包含电子票信息。
 */
public record TicketAutoRefundedPayload(
        String refundNo,
        BigDecimal refundAmount,
        String reason,
        LocalDateTime refundTime
) {
}
