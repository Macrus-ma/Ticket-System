package com.ticket.api.program.dto;

import java.math.BigDecimal;

/**
 * 票档。remainStock 以数据库库存为准。
 */
public record TicketCategoryDTO(
        Long id,
        Long programId,
        String name,
        BigDecimal price,
        Integer totalStock,
        Integer remainStock,
        Integer status,
        Long showTimeId
) {
}
