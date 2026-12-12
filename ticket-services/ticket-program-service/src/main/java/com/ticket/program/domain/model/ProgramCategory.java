package com.ticket.program.domain.model;

/**
 * 节目分类领域模型（演唱会/话剧歌剧/儿童亲子/体育比赛）。
 */
public record ProgramCategory(
        Long id,
        String name,
        Integer sort,
        Integer status
) {
}
