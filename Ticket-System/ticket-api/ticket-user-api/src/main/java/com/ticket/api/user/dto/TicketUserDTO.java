package com.ticket.api.user.dto;

/**
 * 购票人信息（下单时校验归属，避免伪造他人实名信息）。
 */
public record TicketUserDTO(
        Long id,
        Long userId,
        String name,
        Integer idType,
        String idNumber,
        String mobile
) {
}
