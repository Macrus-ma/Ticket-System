package com.ticket.program.domain.search;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 节目搜索文档（Elasticsearch 索引结构）。字段与 ProgramDTO 对齐，搜索命中的结果可直接组装返回。
 */
public record ProgramSearchDocument(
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
