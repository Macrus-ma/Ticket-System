package com.ticket.api.order.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单详情（跨服务传输）。节目信息是下单时的快照，后续节目改价不影响历史订单。
 */
public record OrderDTO(
        String orderNumber,
        Long userId,
        Long programId,
        String programTitle,
        String venueName,
        LocalDateTime showTime,
        BigDecimal totalAmount,
        Integer status,
        String statusDesc,
        LocalDateTime payTime,
        LocalDateTime cancelTime,
        LocalDateTime createTime,
        List<OrderItemDTO> items,
        List<OrderTicketDTO> tickets,
        /**
         * 异步落单标记：true 表示事件已投递、订单正在由消费方落库，
         * 客户端应轮询 {@code GET /order/orders/{orderNumber}} 直到能查到。
         */
        boolean pending,
        Integer failureCode,
        String failureReason,
        Long showTimeId,
        LocalDateTime expireAt,
        BigDecimal refundedAmount,
        Integer refundedTicketCount
) {
}
