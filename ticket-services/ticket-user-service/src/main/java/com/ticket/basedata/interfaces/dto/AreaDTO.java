package com.ticket.basedata.interfaces.dto;

/**
 * 地区节点。type：1 省、2 市、3 区县。
 */
public record AreaDTO(
        Long id,
        Long parentId,
        String name,
        Integer type,
        String code
) {
}
