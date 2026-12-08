package com.ticket.api.program.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 座位图。按票档维度返回：行数、每行座位数、座位列表（含实时状态）。
 */
public record SeatMapDTO(
        Long programId,
        Long categoryId,
        String categoryName,
        BigDecimal price,
        Integer rows,
        Integer seatsPerRow,
        Integer totalSeats,
        Integer remainStock,
        List<SeatDTO> seats
) {
}
