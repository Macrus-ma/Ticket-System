package com.ticket.program.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.program.domain.model.ProgramCategory;
import com.ticket.program.domain.repository.ProgramCategoryRepository;
import com.ticket.program.infrastructure.persistence.mapper.ProgramCategoryMapper;
import com.ticket.program.infrastructure.persistence.po.ProgramCategoryPO;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 节目分类仓储实现。
 */
@Repository
public class ProgramCategoryRepositoryImpl implements ProgramCategoryRepository {

    private final ProgramCategoryMapper programCategoryMapper;

    public ProgramCategoryRepositoryImpl(ProgramCategoryMapper programCategoryMapper) {
        this.programCategoryMapper = programCategoryMapper;
    }

    @Override
    public List<ProgramCategory> findAll() {
        LambdaQueryWrapper<ProgramCategoryPO> wrapper = Wrappers.lambdaQuery();
        wrapper.orderByAsc(ProgramCategoryPO::getSort).orderByAsc(ProgramCategoryPO::getId);
        return programCategoryMapper.selectList(wrapper).stream().map(this::toDomain).toList();
    }

    @Override
    public Optional<ProgramCategory> findById(Long id) {
        return Optional.ofNullable(programCategoryMapper.selectById(id)).map(this::toDomain);
    }

    private ProgramCategory toDomain(ProgramCategoryPO po) {
        return new ProgramCategory(po.getId(), po.getName(), po.getSort(), po.getStatus());
    }
}
