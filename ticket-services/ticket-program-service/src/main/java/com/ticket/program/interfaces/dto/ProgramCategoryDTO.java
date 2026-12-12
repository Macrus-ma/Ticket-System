package com.ticket.program.interfaces.dto;

/**
 * 节目分类响应。
 */
public record ProgramCategoryDTO(
        Long id,
        String name,
        Integer sort
) {
}
