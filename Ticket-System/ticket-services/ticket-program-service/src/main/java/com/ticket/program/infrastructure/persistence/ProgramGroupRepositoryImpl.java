package com.ticket.program.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.program.domain.model.ProgramGroup;
import com.ticket.program.domain.repository.ProgramGroupRepository;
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

    public ProgramGroupRepositoryImpl(ProgramGroupMapper programGroupMapper) {
        this.programGroupMapper = programGroupMapper;
    }

    @Override
    public List<ProgramGroup> findAll() {
        LambdaQueryWrapper<ProgramGroupPO> wrapper = Wrappers.lambdaQuery();
        wrapper.orderByAsc(ProgramGroupPO::getSort).orderByAsc(ProgramGroupPO::getId);
        return programGroupMapper.selectList(wrapper).stream().map(this::toDomain).toList();
    }

    @Override
    public Optional<ProgramGroup> findById(Long id) {
        return Optional.ofNullable(programGroupMapper.selectById(id)).map(this::toDomain);
    }

    @Override
    public void insert(ProgramGroup group) {
        programGroupMapper.insert(toPO(group));
    }

    @Override
    public void update(ProgramGroup group) {
        programGroupMapper.updateById(toPO(group));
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

    private ProgramGroup toDomain(ProgramGroupPO po) {
        return new ProgramGroup(po.getId(), po.getName(), po.getSort(), po.getStatus());
    }

    private ProgramGroupPO toPO(ProgramGroup group) {
        ProgramGroupPO po = new ProgramGroupPO();
        po.setId(group.id());
        po.setName(group.name());
        po.setSort(group.sort());
        po.setStatus(group.status());
        return po;
    }
}
