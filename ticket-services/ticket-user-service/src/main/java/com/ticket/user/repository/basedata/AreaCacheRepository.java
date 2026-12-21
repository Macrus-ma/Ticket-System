package com.ticket.user.repository.basedata;

import com.ticket.user.entity.basedata.Area;

import java.util.List;
import java.util.Optional;

/**
 * 地区缓存端口。业务层只描述“需要缓存什么”，Redis 实现放在 cache 包，
 * 保证应用层不直接依赖具体的缓存技术。
 */
public interface AreaCacheRepository {

    Optional<List<Area>> getCityTree();

    void putCityTree(List<Area> areas);

    Optional<List<Area>> getHotCities();

    void putHotCities(List<Area> areas);

    Optional<Area> getArea(Long id);

    void putArea(Area area);

    Optional<List<Area>> getChildren(Long parentId);

    void putChildren(Long parentId, List<Area> areas);

    /** 数据变更后删除相关缓存（先更新 DB 再删缓存，禁止回填旧值） */
    void evictAreaCaches(Long areaId, Long parentId);
}
