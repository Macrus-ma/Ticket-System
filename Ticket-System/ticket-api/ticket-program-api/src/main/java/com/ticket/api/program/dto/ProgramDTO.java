package com.ticket.api.program.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 节目详情。字段与前端展示对齐，价格取所有票档的最低/最高价。
 */
public record ProgramDTO(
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
        String description,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        Integer status
) {
}
