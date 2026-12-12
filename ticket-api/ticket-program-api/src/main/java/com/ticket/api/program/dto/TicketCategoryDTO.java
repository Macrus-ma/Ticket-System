package com.ticket.api.program.dto;

import java.math.BigDecimal;

/**
 * 票档。库存以 Redis 为扣减权威，DB 的 remainStock 仅作对账基准。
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
