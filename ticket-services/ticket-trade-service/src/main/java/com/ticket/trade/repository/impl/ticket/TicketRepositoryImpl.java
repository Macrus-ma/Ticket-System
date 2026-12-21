package com.ticket.trade.repository.impl.ticket;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.common.core.api.PageResult;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.mapper.ticket.TicketMapper;
import com.ticket.trade.repository.ticket.TicketRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Repository
public class TicketRepositoryImpl extends ServiceImpl<TicketMapper, Ticket> implements TicketRepository {

    @Override
    public List<Ticket> findByOrderNumber(String orderNumber) {
        return baseMapper.selectList(Wrappers.<Ticket>lambdaQuery().
                eq(Ticket::getOrderNumber, orderNumber).
                orderByAsc(Ticket::getId));
    }

    @Override
    public boolean existsByOrderNumber(String orderNumber) {
        return baseMapper.selectCount(Wrappers.<Ticket>lambdaQuery().
                eq(Ticket::getOrderNumber, orderNumber)) > 0;
    }

    @Override
    public Optional<Ticket> findByTicketCode(String ticketCode) {
        return Optional.ofNullable(baseMapper.selectOne(Wrappers.<Ticket>lambdaQuery().
                eq(Ticket::getTicketCode, ticketCode)));
    }

    @Override
    public PageResult<Ticket> pageByUser(Long userId, Integer status, int page, int size) {
        LambdaQueryWrapper<Ticket> wrapper = Wrappers.<Ticket>lambdaQuery().
                eq(Ticket::getUserId, userId).
                eq(status != null, Ticket::getStatus, status).
                orderByAsc(Ticket::getShowTime).
                orderByAsc(Ticket::getId);
        Page<Ticket> result = baseMapper.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(result.getRecords(), result.getTotal(), page, size);
    }

    @Override
    public boolean freezeForRefund(Long ticketId) {
        return baseMapper.update(Wrappers.<Ticket>lambdaUpdate().
                eq(Ticket::getId, ticketId).
                eq(Ticket::getStatus, Ticket.STATUS_VALID).
                set(Ticket::getStatus, Ticket.STATUS_REFUNDING)) > 0;
    }

    @Override
    public boolean markRefunded(Long ticketId, LocalDateTime refundedAt) {
        int updated = baseMapper.update(Wrappers.<Ticket>lambdaUpdate().
                eq(Ticket::getId, ticketId).
                eq(Ticket::getStatus, Ticket.STATUS_REFUNDING).
                set(Ticket::getStatus, Ticket.STATUS_REFUNDED).
                set(Ticket::getRefundedAt, refundedAt));
        if (updated > 0) {
            return true;
        }
        Ticket current = baseMapper.selectById(ticketId);
        return current != null && Objects.equals(current.getStatus(), Ticket.STATUS_REFUNDED);
    }

    @Override
    public boolean unfreezeRefund(Long ticketId) {
        int updated = baseMapper.update(Wrappers.<Ticket>lambdaUpdate().
                eq(Ticket::getId, ticketId).
                eq(Ticket::getStatus, Ticket.STATUS_REFUNDING).
                set(Ticket::getStatus, Ticket.STATUS_VALID));
        if (updated > 0) {
            return true;
        }
        Ticket current = baseMapper.selectById(ticketId);
        return current != null && Objects.equals(current.getStatus(), Ticket.STATUS_VALID);
    }

    @Override
    public boolean beginChange(Long ticketId) {
        return baseMapper.update(Wrappers.<Ticket>lambdaUpdate().
                eq(Ticket::getId, ticketId).
                eq(Ticket::getStatus, Ticket.STATUS_VALID).
                eq(Ticket::getChangeCount, 0).
                set(Ticket::getStatus, Ticket.STATUS_CHANGING)) > 0;
    }

    @Override
    public boolean revertChange(Long ticketId) {
        int updated = baseMapper.update(Wrappers.<Ticket>lambdaUpdate().
                eq(Ticket::getId, ticketId).
                eq(Ticket::getStatus, Ticket.STATUS_CHANGING).
                set(Ticket::getStatus, Ticket.STATUS_VALID));
        if (updated > 0) {
            return true;
        }
        Ticket current = baseMapper.selectById(ticketId);
        return current != null && Objects.equals(current.getStatus(), Ticket.STATUS_VALID);
    }

    @Override
    public boolean completeChange(Ticket changedTicket) {
        return baseMapper.update(Wrappers.<Ticket>lambdaUpdate().
                eq(Ticket::getId, changedTicket.getId()).
                eq(Ticket::getStatus, Ticket.STATUS_CHANGING).
                eq(Ticket::getChangeCount, changedTicket.getChangeCount() - 1).
                set(Ticket::getStatus, Ticket.STATUS_VALID).
                set(Ticket::getChangeCount, changedTicket.getChangeCount()).
                set(Ticket::getShowTimeId, changedTicket.getShowTimeId()).
                set(Ticket::getShowTime, changedTicket.getShowTime()).
                set(Ticket::getCategoryId, changedTicket.getCategoryId()).
                set(Ticket::getCategoryName, changedTicket.getCategoryName() == null ? "" : changedTicket.getCategoryName()).
                set(Ticket::getSeatNo, changedTicket.getSeatNo()).
                set(Ticket::getSeatInfo, changedTicket.getSeatInfo() == null ? "" : changedTicket.getSeatInfo()).
                set(Ticket::getPrice, changedTicket.getPrice())) > 0;
    }

    @Override
    public boolean markUsed(Long ticketId, LocalDateTime usedAt) {
        return baseMapper.update(Wrappers.<Ticket>lambdaUpdate().
                eq(Ticket::getId, ticketId).
                eq(Ticket::getStatus, Ticket.STATUS_VALID).
                set(Ticket::getStatus, Ticket.STATUS_USED).
                set(Ticket::getUsedAt, usedAt)) > 0;
    }

    @Override
    public boolean revokeUsed(Long ticketId) {
        return baseMapper.update(Wrappers.<Ticket>lambdaUpdate().
                eq(Ticket::getId, ticketId).
                eq(Ticket::getStatus, Ticket.STATUS_USED).
                set(Ticket::getStatus, Ticket.STATUS_VALID).
                set(Ticket::getUsedAt, null)) > 0;
    }
}
