package com.ticket.program.interfaces.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 管理端节目分组新增/编辑入参。编辑时未传的 sort/status 保留原值。
 */
public record ProgramGroupSaveRequest(

        @NotBlank(message = "分组名称不能为空")
        @Size(max = 50, message = "分组名称不能超过 50 字")
        String name,

        Integer sort,

        Integer status
) {
}
