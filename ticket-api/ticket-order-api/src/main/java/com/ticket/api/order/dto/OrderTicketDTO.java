package com.ticket.api.order.dto;

/**
 * 订单购票人快照。身份证号在对外接口中必须脱敏。
 */
public record OrderTicketDTO(
        Long ticketUserId,
        String name,
        String idNumber,
        String seatInfo,
        String seatNo
) {
}
