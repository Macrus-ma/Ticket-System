package com.ticket.program.interfaces.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端演出场次新增/编辑入参。编辑时未传的 status 保留原值。
 * 时间字段与 ProgramSaveRequest 保持一致：不单独加 @JsonFormat，沿用项目默认 JSON 时间格式
 * （ISO-8601，yyyy-MM-dd'T'HH:mm:ss）。
 */
public record ProgramShowTimeSaveRequest(

        @NotNull(message = "开演时间不能为空")
        LocalDateTime showTime,

        Integer status,
        List<@NotNull(message = "票档信息不能为空")
             @Valid TicketCategorySaveRequest> categories
) {
}
