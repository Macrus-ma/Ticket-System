package com.ticket.order.domain.model;

import lombok.Getter;

/**
 * 订单购票人快照。证件号只保存脱敏后的值，避免订单服务成为敏感信息泄露入口。
 */
@Getter
public class OrderTicketUser {

    private final Long ticketUserId;
    private final String name;
    private final String idNumber;
    private final String seatInfo;
    private final String seatNo;

    public OrderTicketUser(Long ticketUserId, String name, String idNumber, String seatInfo, String seatNo) {
        this.ticketUserId = ticketUserId;
        this.name = name;
        this.idNumber = maskIdNumber(idNumber);
        this.seatInfo = seatInfo;
        this.seatNo = seatNo;
    }

    private static String maskIdNumber(String idNumber) {
        if (idNumber == null) {
            return "";
        }
        if (idNumber.length() <= 7) {
            return "*".repeat(idNumber.length());
        }
        return idNumber.substring(0, 3) + "********" + idNumber.substring(idNumber.length() - 4);
    }
}
