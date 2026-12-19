package com.ticket.api.notification.event;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 出票失败整单自动退款最终失败事件，供用户及时转人工处理。
 */
public record TicketAutoRefundFailedPayload(
        String refundNo,
        BigDecimal refundAmount,
        String reason,
        String failReason,
        LocalDateTime failedAt
) {
}
