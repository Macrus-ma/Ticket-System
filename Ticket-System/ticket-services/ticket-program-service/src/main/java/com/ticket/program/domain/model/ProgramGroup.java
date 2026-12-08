package com.ticket.program.domain.model;

/**
 * 节目分组领域模型。分组是低频变更的配置数据，前台只展示启用分组。
 * status：1 启用、0 停用。
 */
public record ProgramGroup(
        Long id,
        String name,
        Integer sort,
        Integer status
) {
}
