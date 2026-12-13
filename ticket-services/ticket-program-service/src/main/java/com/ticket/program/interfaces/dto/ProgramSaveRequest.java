package com.ticket.program.interfaces.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端节目新增/编辑入参。编辑时未传的字段（如 subtitle）保留原值。
 */
public record ProgramSaveRequest(

        @NotBlank(message = "节目名称不能为空")
        @Size(max = 200, message = "节目名称不能超过 200 字")
        String title,

        @Size(max = 200, message = "副标题不能超过 200 字")
        String subtitle,

        @NotNull(message = "节目分类不能为空")
        Long categoryId,

        @NotNull(message = "城市ID不能为空")
        Long areaId,

        @Size(max = 50, message = "城市名称不能超过 50 字")
        String cityName,

        @Size(max = 100, message = "场馆名称不能超过 100 字")
        String venueName,

        @NotNull(message = "开演时间不能为空")
        LocalDateTime showTime,

        @Size(max = 500, message = "海报地址不能超过 500 字")
        String posterUrl,

        String description,

        @DecimalMin(value = "0.00", message = "最低票价不能小于 0")
        BigDecimal minPrice,

        @DecimalMin(value = "0.00", message = "最高票价不能小于 0")
        BigDecimal maxPrice,

        Integer status,

        List<@NotNull(message = "票档信息不能为空")
             @Valid TicketCategorySaveRequest> categories
) {
}
