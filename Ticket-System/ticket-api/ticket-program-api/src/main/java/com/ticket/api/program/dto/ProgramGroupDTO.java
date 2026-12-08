package com.ticket.api.program.dto;

/**
 * 节目分组。分组是运营侧的低频配置，sort 决定前台展示顺序。
 * status：1 启用、0 停用（见 d_program_group.status 注释）。
 */
public record ProgramGroupDTO(
        Long id,
        String name,
        Integer sort,
        Integer status
) {
}
