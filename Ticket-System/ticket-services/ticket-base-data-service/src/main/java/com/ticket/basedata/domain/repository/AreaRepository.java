package com.ticket.basedata.domain.repository;

import com.ticket.basedata.domain.model.Area;

import java.util.List;
import java.util.Optional;

/**
 * 地区仓储。基础数据以读为主，写入接口按 spec 标记为可选，因此这里只定义查询。
 */
public interface AreaRepository {

    Optional<Area> findById(Long id);

    /** 按类型查询（type=2 为城市），按 sort、id 升序 */
    List<Area> listByType(Integer type);

    /** 热门城市：hot=1 且 type=2 */
    List<Area> listHotCities();

    /** 子地区（parentId 精确匹配），按 sort、id 升序 */
    List<Area> listByParentId(Long parentId);
}
