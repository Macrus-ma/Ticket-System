package com.ticket.program.domain.model;

import java.math.BigDecimal;

/**
 * 票档领域模型。remainStock 是数据库余量（对账基准），实时可售余量以 Redis 库存 hash 为准。
 */
public record TicketCategory(
        Long id,
        Long programId,
        String name,
        BigDecimal price,
        Integer totalStock,
        Integer remainStock,
        Integer version,
        Integer status,
        Long showTimeId
) {
}
