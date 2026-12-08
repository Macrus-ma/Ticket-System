package com.ticket.basedata.interfaces.dto;

/**
 * 地区响应（公共接口）。包含 hot/sort，便于前端做热门标记与排序展示。
 */
public record AreaResponse(
        Long id,
        Long parentId,
        String name,
        Integer type,
        String code,
        Integer hot,
        Integer sort
) {
}
