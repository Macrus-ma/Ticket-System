package com.ticket.api.ticket.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 按票改签结果（内部接口）。补款待支付时返回 payUrl/payExpireAt。
 */
public record TicketChangeResultDTO(
        String changeNo,
        String ticketCode,
        Integer status,
        String statusDescription,
        LocalDateTime fromShowTime,
        LocalDateTime toShowTime,
        String fromCategoryName,
        String toCategoryName,
        BigDecimal fromPrice,
        BigDecimal toPrice,
        BigDecimal priceDiff,
        String payUrl,
        Integer payStatus,
        LocalDateTime payExpireAt,
        Integer refundStatus,
        String refundStatusDescription
) {
}
