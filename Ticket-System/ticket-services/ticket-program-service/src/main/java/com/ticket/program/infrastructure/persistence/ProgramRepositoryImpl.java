package com.ticket.program.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.repository.ProgramRepository;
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

    public ProgramRepositoryImpl(ProgramMapper programMapper) {
        this.programMapper = programMapper;
    }

    @Override
    public Optional<Program> findById(Long id) {
        return Optional.ofNullable(programMapper.selectById(id)).map(this::toDomain);
    }

    @Override
    public List<Long> findAllIds() {
        return programMapper.selectList(new QueryWrapper<ProgramPO>().select("id")).stream()
                .map(ProgramPO::getId)
                .toList();
    }

    @Override
    public List<Program> findPage(Long cityId, Long categoryId, String keyword, String sort, int offset, int limit) {
        LambdaQueryWrapper<ProgramPO> wrapper = buildQuery(cityId, categoryId, keyword);
        applySort(wrapper, sort);
        return programMapper.selectPage(paginate(offset, limit), wrapper)
                .getRecords().stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public long count(Long cityId, Long categoryId, String keyword) {
        Long total = programMapper.selectCount(buildQuery(cityId, categoryId, keyword));
        return total == null ? 0L : total;
    }

    @Override
    public List<Program> searchOnSale(Long cityId, String keyword, int offset, int limit) {
        LambdaQueryWrapper<ProgramPO> wrapper = buildQuery(cityId, null, keyword);
        // AI 搜索只应看到“在售 + 未开演”的节目，否则会把过期节目推荐给用户
        wrapper.eq(ProgramPO::getStatus, 1)
                .gt(ProgramPO::getShowTime, LocalDateTime.now())
                .orderByAsc(ProgramPO::getShowTime);
        return programMapper.selectPage(paginate(offset, limit), wrapper)
                .getRecords().stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public List<Program> findAll() {
        return programMapper.selectList(Wrappers.<ProgramPO>lambdaQuery()
                        .orderByAsc(ProgramPO::getShowTime))
                .stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public void insert(Program program) {
        programMapper.insert(toPO(program));
    }

    @Override
    public void update(Program program) {
        programMapper.updateById(toPO(program));
    }

    @Override
    public boolean updateStatus(Long id, Integer status) {
        LambdaUpdateWrapper<ProgramPO> wrapper = Wrappers.lambdaUpdate();
        wrapper.eq(ProgramPO::getId, id).set(ProgramPO::getStatus, status);
        return programMapper.update(null, wrapper) > 0;
    }

    private LambdaQueryWrapper<ProgramPO> buildQuery(Long cityId, Long categoryId, String keyword) {
        LambdaQueryWrapper<ProgramPO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(cityId != null, ProgramPO::getAreaId, cityId)
                .eq(categoryId != null, ProgramPO::getCategoryId, categoryId)
                // keyword 用 LIKE 走 MySQL，不引入 ES；格式串由 MyBatis-Plus 生成，避免拼接注入
                .like(StringUtils.hasText(keyword), ProgramPO::getTitle, keyword);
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

    private Program toDomain(ProgramPO po) {
        return new Program(
                po.getId(),
                po.getTitle(),
                po.getSubtitle(),
                po.getCategoryId(),
                po.getAreaId(),
                po.getCityName(),
                po.getVenueName(),
                po.getShowTime(),
                po.getPosterUrl(),
                po.getDescription(),
                po.getMinPrice(),
                po.getMaxPrice(),
                po.getStatus()
        );
    }

    private ProgramPO toPO(Program program) {
        ProgramPO po = new ProgramPO();
        po.setId(program.id());
        po.setTitle(program.title());
        po.setSubtitle(program.subtitle());
        po.setCategoryId(program.categoryId());
        po.setAreaId(program.areaId());
        po.setCityName(program.cityName());
        po.setVenueName(program.venueName());
        po.setShowTime(program.showTime());
        po.setPosterUrl(program.posterUrl());
        po.setDescription(program.description());
        po.setMinPrice(program.minPrice());
        po.setMaxPrice(program.maxPrice());
        po.setStatus(program.status());
        return po;
    }
}
