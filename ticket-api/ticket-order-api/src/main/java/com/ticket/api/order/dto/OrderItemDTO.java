package com.ticket.api.order.dto;

import java.math.BigDecimal;

/**
 * 订单明细（按票档聚合）。
 */
public record OrderItemDTO(
        Long categoryId,
        String categoryName,
        BigDecimal price,
        Integer quantity
) {
}
