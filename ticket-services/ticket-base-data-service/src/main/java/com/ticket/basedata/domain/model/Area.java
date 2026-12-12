package com.ticket.basedata.domain.model;

/**
 * 地区领域模型。
 *
 * @param id       雪花 ID
 * @param parentId 父级 ID，0 为根
 * @param name     地区名称
 * @param type     1 省、2 市、3 区县
 * @param code     行政区划编码
 * @param hot      1 热门城市
 * @param sort     排序值，越小越靠前
 */
public record Area(
        Long id,
        Long parentId,
        String name,
        Integer type,
        String code,
        Integer hot,
        Integer sort
) {
}
