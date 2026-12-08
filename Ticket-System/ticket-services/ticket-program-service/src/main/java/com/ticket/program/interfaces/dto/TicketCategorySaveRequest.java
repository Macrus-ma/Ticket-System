package com.ticket.program.interfaces.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 管理端新增节目时附带的票档入参。余量不传时默认等于总库存。
 */
public record TicketCategorySaveRequest(

        @NotBlank(message = "票档名称不能为空")
        @Size(max = 50, message = "票档名称不能超过 50 字")
        String name,

        @NotNull(message = "票档价格不能为空")
        @DecimalMin(value = "0.01", message = "票档价格必须大于 0")
        BigDecimal price,

        @NotNull(message = "票档总库存不能为空")
        @Min(value = 0, message = "票档总库存不能小于 0")
        Integer totalStock,

        @Min(value = 0, message = "票档余量不能小于 0")
        Integer remainStock,

        Integer status
) {
}
