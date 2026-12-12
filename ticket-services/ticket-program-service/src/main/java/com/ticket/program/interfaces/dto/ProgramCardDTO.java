package com.ticket.program.interfaces.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 节目列表卡片。只保留列表展示字段，避免把description等大字段带到列表响应里。
 */
public record ProgramCardDTO(
        Long id,
        String title,
        String subtitle,
        Long categoryId,
        String categoryName,
        Long areaId,
        String cityName,
        String venueName,
        LocalDateTime showTime,
        String posterUrl,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        Integer status
) {
}
