package com.ticket.program.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.repository.ProgramRepository;
import com.ticket.program.infrastructure.persistence.converter.ProgramConverter;
import com.ticket.program.infrastructure.persistence.mapper.ProgramMapper;
import com.ticket.program.infrastructure.persistence.po.ProgramPO;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 节目仓储实现。PO ↔ 领域模型的转换集中在这里，应用层只看到领域对象。
 */
@Repository
public class ProgramRepositoryImpl implements ProgramRepository {

    private final ProgramMapper programMapper;
    private final ProgramConverter programConverter;

    public ProgramRepositoryImpl(ProgramMapper programMapper, ProgramConverter programConverter) {
        this.programMapper = programMapper;
        this.programConverter = programConverter;
    }

    @Override
    public Optional<Program> findById(Long id) {
        return Optional.ofNullable(programMapper.selectById(id)).map(programConverter::toDomain);
    }

    @Override
    public List<Long> findAllIds() {
        return programMapper.selectList(Wrappers.<ProgramPO>lambdaQuery().select(ProgramPO::getId)).stream().
                map(ProgramPO::getId).
                toList();
    }

    @Override
    public List<Program> findPage(Long cityId, Long categoryId, String keyword, String sort, int offset, int limit) {
        LambdaQueryWrapper<ProgramPO> wrapper = buildQuery(cityId, categoryId, keyword);
        applySort(wrapper, sort);
        return programMapper.selectPage(paginate(offset, limit), wrapper).
                getRecords().stream().
                map(programConverter::toDomain).
                toList();
    }

    @Override
    public long count(Long cityId, Long categoryId, String keyword) {
        return programMapper.selectCount(buildQuery(cityId, categoryId, keyword));
    }

    @Override
    public List<Program> searchOnSale(Long cityId, String keyword, int offset, int limit) {
        LambdaQueryWrapper<ProgramPO> wrapper = buildQuery(cityId, null, keyword);
        // AI 搜索只应看到“在售 + 未开演”的节目，否则会把过期节目推荐给用户
        wrapper.eq(ProgramPO::getStatus, 1).
                gt(ProgramPO::getShowTime, LocalDateTime.now()).
                orderByAsc(ProgramPO::getShowTime);
        return programMapper.selectPage(paginate(offset, limit), wrapper).
                getRecords().stream().
                map(programConverter::toDomain).
                toList();
    }

    @Override
    public List<Program> findAll() {
        return programMapper.selectList(Wrappers.<ProgramPO>lambdaQuery().
                        orderByAsc(ProgramPO::getShowTime)).
                stream().
                map(programConverter::toDomain).
                toList();
    }

    @Override
    public void insert(Program program) {
        programMapper.insert(programConverter.toPO(program));
    }

    @Override
    public void update(Program program) {
        programMapper.updateById(programConverter.toPO(program));
    }

    @Override
    public boolean updateStatus(Long id, Integer status) {
        LambdaUpdateWrapper<ProgramPO> wrapper = Wrappers.lambdaUpdate();
        wrapper.eq(ProgramPO::getId, id).set(ProgramPO::getStatus, status);
        return programMapper.update(null, wrapper) > 0;
    }

    private LambdaQueryWrapper<ProgramPO> buildQuery(Long cityId, Long categoryId, String keyword) {
        LambdaQueryWrapper<ProgramPO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(cityId != null, ProgramPO::getAreaId, cityId).
                eq(categoryId != null, ProgramPO::getCategoryId, categoryId).
                // keyword 用 LIKE 走 MySQL，不引入 ES；格式串由 MyBatis-Plus 生成，避免拼接注入
                like(StringUtils.hasText(keyword), ProgramPO::getTitle, keyword);
        return wrapper;
    }

    private void applySort(LambdaQueryWrapper<ProgramPO> wrapper, String sort) {
        // 排序字段必须白名单化：直接拼 sort 参数会引入 SQL 注入
        if ("priceAsc".equals(sort)) {
            wrapper.orderByAsc(ProgramPO::getMinPrice);
        } else if ("priceDesc".equals(sort)) {
            wrapper.orderByDesc(ProgramPO::getMinPrice);
        } else {
            wrapper.orderByAsc(ProgramPO::getShowTime);
        }
    }

    private Page<ProgramPO> paginate(int offset, int limit) {
        int size = Math.max(limit, 1);
        long current = offset < size ? 1L : (offset / (long) size) + 1;
        return new Page<>(current, size);
    }
}
