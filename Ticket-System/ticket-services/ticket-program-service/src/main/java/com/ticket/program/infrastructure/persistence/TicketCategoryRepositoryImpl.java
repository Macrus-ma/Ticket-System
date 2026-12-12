package com.ticket.program.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.TicketCategoryRepository;
import com.ticket.program.infrastructure.persistence.mapper.TicketCategoryMapper;
import com.ticket.program.infrastructure.persistence.po.TicketCategoryPO;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 票档仓储实现。
 */
@Repository
public class TicketCategoryRepositoryImpl implements TicketCategoryRepository {

    private final TicketCategoryMapper ticketCategoryMapper;

    public TicketCategoryRepositoryImpl(TicketCategoryMapper ticketCategoryMapper) {
        this.ticketCategoryMapper = ticketCategoryMapper;
    }

    @Override
    public Optional<TicketCategory> findById(Long id) {
        return Optional.ofNullable(ticketCategoryMapper.selectById(id)).map(this::toDomain);
    }

    @Override
    public List<TicketCategory> findByProgramId(Long programId) {
        LambdaQueryWrapper<TicketCategoryPO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(TicketCategoryPO::getProgramId, programId)
                .orderByAsc(TicketCategoryPO::getPrice)
                .orderByAsc(TicketCategoryPO::getId);
        return ticketCategoryMapper.selectList(wrapper).stream().map(this::toDomain).toList();
    }

    @Override
    public List<TicketCategory> findAll(int offset, int limit) {
        int size = Math.max(limit, 1);
        long current = offset < size ? 1L : (offset / (long) size) + 1;
        LambdaQueryWrapper<TicketCategoryPO> wrapper = Wrappers.lambdaQuery();
        wrapper.orderByAsc(TicketCategoryPO::getId);
        return ticketCategoryMapper.selectPage(new Page<>(current, size), wrapper)
                .getRecords().stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public int deductStock(Long id, int quantity) {
        return ticketCategoryMapper.deductStock(id, quantity);
    }

    @Override
    public int increaseStock(Long id, int quantity) {
        return ticketCategoryMapper.increaseStock(id, quantity);
    }

    @Override
    public void insertBatch(List<TicketCategory> categories) {
        for (TicketCategory category : categories) {
            ticketCategoryMapper.insert(toPO(category));
        }
    }

    private TicketCategory toDomain(TicketCategoryPO po) {
        return new TicketCategory(
                po.getId(),
                po.getProgramId(),
                po.getName(),
                po.getPrice(),
                po.getTotalStock(),
                po.getRemainStock(),
                po.getVersion(),
                po.getStatus(),
                po.getShowTimeId()
        );
    }

    private TicketCategoryPO toPO(TicketCategory category) {
        TicketCategoryPO po = new TicketCategoryPO();
        po.setId(category.id());
        po.setProgramId(category.programId());
        po.setShowTimeId(category.showTimeId());
        po.setName(category.name());
        po.setPrice(category.price());
        po.setTotalStock(category.totalStock());
        po.setRemainStock(category.remainStock());
        po.setVersion(category.version() == null ? 0 : category.version());
        po.setStatus(category.status());
        return po;
    }
}
