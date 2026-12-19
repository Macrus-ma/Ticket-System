package com.ticket.order.interfaces.dto;

import java.time.LocalDateTime;

/**
 * 订单状态轮询响应，只返回前端轮询关心的字段。
 */
public record OrderStatusResponse(
        String orderNumber,
        Integer status,
        String statusDesc,
        LocalDateTime payTime,
        LocalDateTime cancelTime,
        boolean pending,
        Integer failureCode,
        String failureReason
) {
}
