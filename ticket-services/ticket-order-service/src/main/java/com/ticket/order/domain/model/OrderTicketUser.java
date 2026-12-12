package com.ticket.order.domain.model;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;

/**
 * 订单购票人快照。证件号只保存脱敏后的值，避免订单服务成为敏感信息泄露入口。
 */
@Getter
@Setter
@AllArgsConstructor
public class OrderTicketUser {

    private Long ticketUserId;
    private String name;
    private String idNumber;
    private String seatInfo;
}
