package com.ticket.program.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.program.domain.model.ProgramGroup;
import com.ticket.program.domain.repository.ProgramGroupRepository;
import com.ticket.program.infrastructure.persistence.converter.ProgramGroupConverter;
import com.ticket.program.infrastructure.persistence.mapper.ProgramGroupMapper;
import com.ticket.program.infrastructure.persistence.po.ProgramGroupPO;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 节目分组仓储实现。
 */
@Repository
public class ProgramGroupRepositoryImpl implements ProgramGroupRepository {

    private final ProgramGroupMapper programGroupMapper;
    private final ProgramGroupConverter programGroupConverter;

    public ProgramGroupRepositoryImpl(ProgramGroupMapper programGroupMapper, ProgramGroupConverter programGroupConverter) {
        this.programGroupMapper = programGroupMapper;
        this.programGroupConverter = programGroupConverter;
    }

    @Override
    public List<ProgramGroup> findAll() {
        LambdaQueryWrapper<ProgramGroupPO> wrapper = Wrappers.lambdaQuery();
        wrapper.orderByAsc(ProgramGroupPO::getSort).orderByAsc(ProgramGroupPO::getId);
        return programGroupMapper.selectList(wrapper).stream().map(programGroupConverter::toDomain).toList();
    }

    @Override
    public Optional<ProgramGroup> findById(Long id) {
        return Optional.ofNullable(programGroupMapper.selectById(id)).map(programGroupConverter::toDomain);
    }

    @Override
    public void insert(ProgramGroup group) {
        programGroupMapper.insert(programGroupConverter.toPO(group));
    }

    @Override
    public void update(ProgramGroup group) {
        programGroupMapper.updateById(programGroupConverter.toPO(group));
    }

    @Override
    public boolean updateStatus(Long id, Integer status) {
        LambdaUpdateWrapper<ProgramGroupPO> wrapper = Wrappers.lambdaUpdate();
        wrapper.eq(ProgramGroupPO::getId, id).set(ProgramGroupPO::getStatus, status);
        return programGroupMapper.update(null, wrapper) > 0;
    }

    @Override
    public boolean deleteById(Long id) {
        // @TableLogic 生效，这里执行的是 deleted=1 的逻辑删除，历史数据仍可追溯
        return programGroupMapper.deleteById(id) > 0;
    }
}
