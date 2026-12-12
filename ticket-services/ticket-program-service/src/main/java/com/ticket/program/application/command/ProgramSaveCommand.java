package com.ticket.program.application.command;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 节目保存命令（新增/编辑共用）。票档只在新增时随节目一起落库，编辑不改票档与库存。
 */
public record ProgramSaveCommand(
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
        Integer status,
        List<TicketCategoryCommand> categories
) {
}
