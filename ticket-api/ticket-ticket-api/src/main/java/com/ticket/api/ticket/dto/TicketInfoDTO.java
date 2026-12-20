package com.ticket.api.ticket.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电子票只读信息（内部接口）。用于 Agent 查询用户票夹、票面详情，不包含证件号等敏感字段。
 */
public record TicketInfoDTO(
        String ticketCode,
        String orderNumber,
        Long programId,
        Long showTimeId,
        Long categoryId,
        String seatNo,
        String programTitle,
        String venueName,
        LocalDateTime showTime,
        String categoryName,
        String seatInfo,
        String holderName,
        BigDecimal price,
        Integer status,
        String statusDescription,
        Integer changeCount,
        LocalDateTime issuedAt,
        LocalDateTime usedAt
) {
}
