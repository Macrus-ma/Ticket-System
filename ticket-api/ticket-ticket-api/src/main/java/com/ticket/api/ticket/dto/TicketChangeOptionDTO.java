package com.ticket.api.ticket.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 改签可选场次与票档（内部接口）。
 */
public record TicketChangeOptionDTO(
        Long showTimeId,
        LocalDateTime showTime,
        Long categoryId,
        String categoryName,
        BigDecimal price,
        BigDecimal priceDiff
) {
}
