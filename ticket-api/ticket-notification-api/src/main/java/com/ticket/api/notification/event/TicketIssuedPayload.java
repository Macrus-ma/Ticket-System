package com.ticket.api.notification.event;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 出票成功通知的展示数据。只放展示需要的字段，不放证件号等敏感信息。
 */
public record TicketIssuedPayload(
        Long programId,
        String programTitle,
        String venueName,
        LocalDateTime showTime,
        String categoryName,
        Integer quantity,
        BigDecimal totalAmount,
        LocalDateTime payTime
) {
}
