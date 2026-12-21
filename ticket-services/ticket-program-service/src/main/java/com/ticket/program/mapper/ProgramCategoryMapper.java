package com.ticket.program.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.program.entity.ProgramCategory;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;
import java.util.Optional;

/**
 * 节目分类 Mapper。
 */
@Mapper
public interface ProgramCategoryMapper extends BaseMapper<ProgramCategory> {

    default List<ProgramCategory> findAll() {
        LambdaQueryWrapper<ProgramCategory> wrapper = Wrappers.lambdaQuery();
        wrapper.orderByAsc(ProgramCategory::getSort).orderByAsc(ProgramCategory::getId);
        return selectList(wrapper);
    }

    default Optional<ProgramCategory> findById(Long id) {
        return Optional.ofNullable(selectById(id));
    }
}
