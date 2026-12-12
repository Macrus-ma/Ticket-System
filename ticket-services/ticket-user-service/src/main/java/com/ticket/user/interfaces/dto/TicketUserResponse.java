package com.ticket.user.interfaces.dto;

/**
 * 购票人响应。只包含脱敏证件号，明文只走内部接口。
 */
public record TicketUserResponse(Long id, String name, Integer idType, String idMasked, String mobile) {
}
