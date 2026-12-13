package com.ticket.basedata.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.basedata.domain.model.Area;
import com.ticket.basedata.domain.repository.AreaRepository;
import com.ticket.basedata.infrastructure.persistence.converter.AreaConverter;
import com.ticket.basedata.infrastructure.persistence.mapper.AreaMapper;
import com.ticket.basedata.infrastructure.persistence.po.AreaPO;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 地区仓储实现：PO 与领域模型转换集中在这里。
 */
@Repository
public class AreaRepositoryImpl implements AreaRepository {

    private final AreaMapper areaMapper;
    private final AreaConverter areaConverter;

    public AreaRepositoryImpl(AreaMapper areaMapper, AreaConverter areaConverter) {
        this.areaMapper = areaMapper;
        this.areaConverter = areaConverter;
    }

    @Override
    public Optional<Area> findById(Long id) {
        return Optional.ofNullable(areaMapper.selectById(id)).map(areaConverter::toDomain);
    }

    @Override
    public List<Area> listByType(Integer type) {
        LambdaQueryWrapper<AreaPO> wrapper = new LambdaQueryWrapper<AreaPO>().
                eq(AreaPO::getType, type).
                orderByAsc(AreaPO::getSort).
                orderByAsc(AreaPO::getId);
        return areaMapper.selectList(wrapper).stream().map(areaConverter::toDomain).toList();
    }

    @Override
    public List<Area> listHotCities() {
        LambdaQueryWrapper<AreaPO> wrapper = new LambdaQueryWrapper<AreaPO>().
                eq(AreaPO::getHot, 1).
                eq(AreaPO::getType, 2).
                orderByAsc(AreaPO::getSort).
                orderByAsc(AreaPO::getId);
        return areaMapper.selectList(wrapper).stream().map(areaConverter::toDomain).toList();
    }

    @Override
    public List<Area> listByParentId(Long parentId) {
        LambdaQueryWrapper<AreaPO> wrapper = new LambdaQueryWrapper<AreaPO>().
                eq(AreaPO::getParentId, parentId).
                orderByAsc(AreaPO::getSort).
                orderByAsc(AreaPO::getId);
        return areaMapper.selectList(wrapper).stream().map(areaConverter::toDomain).toList();
    }
}
