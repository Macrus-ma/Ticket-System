package com.ticket.user.mapper.basedata;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.user.entity.basedata.Area;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;
import java.util.Optional;

/**
 * 地区表 Mapper。显式 @Mapper，避免跨服务误扫。
 */
@Mapper
public interface AreaMapper extends BaseMapper<Area> {

    default Optional<Area> findById(Long id) {
        return Optional.ofNullable(selectById(id));
    }

    default List<Area> listByType(Integer type) {
        LambdaQueryWrapper<Area> wrapper = new LambdaQueryWrapper<Area>().
                eq(Area::getType, type).
                orderByAsc(Area::getSort).
                orderByAsc(Area::getId);
        return selectList(wrapper);
    }

    default List<Area> listHotCities() {
        LambdaQueryWrapper<Area> wrapper = new LambdaQueryWrapper<Area>().
                eq(Area::getHot, 1).
                eq(Area::getType, 2).
                orderByAsc(Area::getSort).
                orderByAsc(Area::getId);
        return selectList(wrapper);
    }

    default List<Area> listByParentId(Long parentId) {
        LambdaQueryWrapper<Area> wrapper = new LambdaQueryWrapper<Area>().
                eq(Area::getParentId, parentId).
                orderByAsc(Area::getSort).
                orderByAsc(Area::getId);
        return selectList(wrapper);
    }
}
