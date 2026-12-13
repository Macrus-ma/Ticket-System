package com.ticket.program.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.program.domain.model.ProgramShowTime;
import com.ticket.program.domain.repository.ProgramShowTimeRepository;
import com.ticket.program.infrastructure.persistence.converter.ProgramShowTimeConverter;
import com.ticket.program.infrastructure.persistence.mapper.ProgramShowTimeMapper;
import com.ticket.program.infrastructure.persistence.po.ProgramShowTimePO;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 演出场次仓储实现。场次按开演时间升序返回，与前台“近期场次”的展示顺序一致。
 */
@Repository
public class ProgramShowTimeRepositoryImpl implements ProgramShowTimeRepository {

    private final ProgramShowTimeMapper programShowTimeMapper;
    private final ProgramShowTimeConverter programShowTimeConverter;

    public ProgramShowTimeRepositoryImpl(ProgramShowTimeMapper programShowTimeMapper, ProgramShowTimeConverter programShowTimeConverter) {
        this.programShowTimeMapper = programShowTimeMapper;
        this.programShowTimeConverter = programShowTimeConverter;
    }

    @Override
    public Optional<ProgramShowTime> findById(Long id) {
        return Optional.ofNullable(programShowTimeMapper.selectById(id)).map(programShowTimeConverter::toDomain);
    }

    @Override
    public List<ProgramShowTime> findByProgramId(Long programId) {
        LambdaQueryWrapper<ProgramShowTimePO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(ProgramShowTimePO::getProgramId, programId).
                orderByAsc(ProgramShowTimePO::getShowTime).
                orderByAsc(ProgramShowTimePO::getId);
        return programShowTimeMapper.selectList(wrapper).stream().map(programShowTimeConverter::toDomain).toList();
    }

    @Override
    public void insert(ProgramShowTime showTime) {
        programShowTimeMapper.insert(programShowTimeConverter.toPO(showTime));
    }

    @Override
    public void update(ProgramShowTime showTime) {
        programShowTimeMapper.updateById(programShowTimeConverter.toPO(showTime));
    }

    @Override
    public boolean updateStatus(Long id, Integer status) {
        LambdaUpdateWrapper<ProgramShowTimePO> wrapper = Wrappers.lambdaUpdate();
        wrapper.eq(ProgramShowTimePO::getId, id).set(ProgramShowTimePO::getStatus, status);
        return programShowTimeMapper.update(null, wrapper) > 0;
    }

    @Override
    public boolean deleteById(Long id) {
        // @TableLogic 生效，逻辑删除保留历史场次供订单/对账回溯
        return programShowTimeMapper.deleteById(id) > 0;
    }
}
