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
        List<OrderTicketDTO> tickets
) {
}
