package com.ticket.api.program.dto;

/**
 * 座位确认请求：订单支付成功后，把该订单锁定的座位从“锁定”迁移到“已售”。
 */
public record SeatConfirmRequest(String orderNumber) {
}
