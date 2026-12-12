package com.ticket.program.domain.model;

import lombok.Builder;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 节目领域模型。与 PO 分离，避免 deleted/version 等持久化字段泄漏到应用层。
 * status：1 在售、2 停售（与 DDL 注释保持一致）。
 */
@Builder(toBuilder = true)
public record Program(
        Long id,
        String title,
        String subtitle,
        Long categoryId,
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
