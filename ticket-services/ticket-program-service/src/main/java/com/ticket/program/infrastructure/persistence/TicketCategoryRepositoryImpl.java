package com.ticket.program.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.TicketCategoryRepository;
import com.ticket.program.infrastructure.persistence.converter.TicketCategoryConverter;
import com.ticket.program.infrastructure.persistence.mapper.TicketCategoryMapper;
import com.ticket.program.infrastructure.persistence.po.TicketCategoryPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 票档仓储实现。
 */
@Repository
public class TicketCategoryRepositoryImpl implements TicketCategoryRepository {

    private final TicketCategoryMapper ticketCategoryMapper;
    private final TicketCategoryConverter ticketCategoryConverter;

    public TicketCategoryRepositoryImpl(TicketCategoryMapper ticketCategoryMapper, TicketCategoryConverter ticketCategoryConverter) {
        this.ticketCategoryMapper = ticketCategoryMapper;
        this.ticketCategoryConverter = ticketCategoryConverter;
    }

    @Override
    public Optional<TicketCategory> findById(Long id) {
        return Optional.ofNullable(ticketCategoryMapper.selectById(id)).map(ticketCategoryConverter::toDomain);
    }

    @Override
    public Optional<TicketCategory> findByIdForUpdate(Long id) {
        return Optional.ofNullable(ticketCategoryMapper.selectByIdForUpdate(id)).map(ticketCategoryConverter::toDomain);
    }

    @Override
    public List<TicketCategory> findByProgramId(Long programId, Long showTimeId) {
        LambdaQueryWrapper<TicketCategoryPO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(TicketCategoryPO::getProgramId, programId).
                eq(showTimeId != null, TicketCategoryPO::getShowTimeId, showTimeId).
                orderByAsc(TicketCategoryPO::getPrice).
                orderByAsc(TicketCategoryPO::getId);
        return ticketCategoryMapper.selectList(wrapper).stream().map(ticketCategoryConverter::toDomain).toList();
    }

    @Override
    public List<TicketCategory> findAll(int offset, int limit) {
        int size = Math.max(limit, 1);
        long current = offset < size ? 1L : (offset / (long) size) + 1;
        LambdaQueryWrapper<TicketCategoryPO> wrapper = Wrappers.lambdaQuery();
        wrapper.orderByAsc(TicketCategoryPO::getId);
        return ticketCategoryMapper.selectPage(new Page<>(current, size), wrapper).
                getRecords().stream().
                map(ticketCategoryConverter::toDomain).
                toList();
    }

    @Override
    public int deductStock(Long id, int quantity) {
        return ticketCategoryMapper.deductStock(id, quantity);
    }

    @Override
    public int deductAvailableStock(Long id, Long programId, Long showTimeId, int quantity, LocalDateTime now) {
        return ticketCategoryMapper.deductAvailableStock(id, programId, showTimeId, quantity, now);
    }

    @Override
    public int increaseStock(Long id, int quantity) {
        return ticketCategoryMapper.increaseStock(id, quantity);
    }

    @Override
    public void insertBatch(List<TicketCategory> categories) {
        for (TicketCategory category : categories) {
            ticketCategoryMapper.insert(ticketCategoryConverter.toPO(category));
        }
    }
}
