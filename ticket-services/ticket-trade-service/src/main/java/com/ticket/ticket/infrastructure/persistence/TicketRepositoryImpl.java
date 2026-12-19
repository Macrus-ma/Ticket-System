package com.ticket.ticket.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.common.core.api.PageResult;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.repository.TicketRepository;
import com.ticket.ticket.infrastructure.persistence.mapper.TicketMapper;
import com.ticket.ticket.infrastructure.persistence.po.TicketPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.time.LocalDateTime;
import java.util.Objects;

@Repository
@RequiredArgsConstructor
public class TicketRepositoryImpl implements TicketRepository {

    private final TicketMapper tickets;

    @Override
    public List<Ticket> findByOrderNumber(String orderNumber) {
        return tickets.selectList(Wrappers.<TicketPO>lambdaQuery().
                        eq(TicketPO::getOrderNumber, orderNumber).
                        orderByAsc(TicketPO::getId)).
                stream().
                map(this::toDomain).
                toList();
    }

    @Override
    public boolean existsByOrderNumber(String orderNumber) {
        return tickets.selectCount(Wrappers.<TicketPO>lambdaQuery().
                eq(TicketPO::getOrderNumber, orderNumber)) > 0;
    }

    @Override
    public Optional<Ticket> findByTicketCode(String ticketCode) {
        return Optional.ofNullable(tickets.selectOne(Wrappers.<TicketPO>lambdaQuery().
                        eq(TicketPO::getTicketCode, ticketCode))).
                map(this::toDomain);
    }

    @Override
    public void insert(Ticket ticket) {
        tickets.insert(toPO(ticket));
    }

    @Override
    public PageResult<Ticket> pageByUser(Long userId, Integer status, int page, int size) {
        LambdaQueryWrapper<TicketPO> wrapper = Wrappers.<TicketPO>lambdaQuery().
                eq(TicketPO::getUserId, userId).
                eq(status != null, TicketPO::getStatus, status).
                orderByAsc(TicketPO::getShowTime).
                orderByAsc(TicketPO::getId);
        Page<TicketPO> result = tickets.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(result.getRecords().stream().map(this::toDomain).toList(),
                result.getTotal(), page, size);
    }

    @Override
    public boolean freezeForRefund(Long ticketId) {
        return tickets.update(Wrappers.<TicketPO>lambdaUpdate().
                eq(TicketPO::getId, ticketId).
                eq(TicketPO::getStatus, Ticket.STATUS_VALID).
                set(TicketPO::getStatus, Ticket.STATUS_REFUNDING)) > 0;
    }

    @Override
    public boolean markRefunded(Long ticketId, LocalDateTime refundedAt) {
        int updated = tickets.update(Wrappers.<TicketPO>lambdaUpdate().
                eq(TicketPO::getId, ticketId).
                eq(TicketPO::getStatus, Ticket.STATUS_REFUNDING).
                set(TicketPO::getStatus, Ticket.STATUS_REFUNDED).
                set(TicketPO::getRefundedAt, refundedAt));
        if (updated > 0) {
            return true;
        }
        TicketPO current = tickets.selectById(ticketId);
        return current != null && Objects.equals(current.getStatus(), Ticket.STATUS_REFUNDED);
    }

    @Override
    public boolean unfreezeRefund(Long ticketId) {
        int updated = tickets.update(Wrappers.<TicketPO>lambdaUpdate().
                eq(TicketPO::getId, ticketId).
                eq(TicketPO::getStatus, Ticket.STATUS_REFUNDING).
                set(TicketPO::getStatus, Ticket.STATUS_VALID));
        if (updated > 0) {
            return true;
        }
        TicketPO current = tickets.selectById(ticketId);
        return current != null && Objects.equals(current.getStatus(), Ticket.STATUS_VALID);
    }

    @Override
    public boolean beginChange(Long ticketId) {
        return tickets.update(Wrappers.<TicketPO>lambdaUpdate().
                eq(TicketPO::getId, ticketId).
                eq(TicketPO::getStatus, Ticket.STATUS_VALID).
                eq(TicketPO::getChangeCount, 0).
                set(TicketPO::getStatus, Ticket.STATUS_CHANGING)) > 0;
    }

    @Override
    public boolean revertChange(Long ticketId) {
        int updated = tickets.update(Wrappers.<TicketPO>lambdaUpdate().
                eq(TicketPO::getId, ticketId).
                eq(TicketPO::getStatus, Ticket.STATUS_CHANGING).
                set(TicketPO::getStatus, Ticket.STATUS_VALID));
        if (updated > 0) {
            return true;
        }
        TicketPO current = tickets.selectById(ticketId);
        return current != null && Objects.equals(current.getStatus(), Ticket.STATUS_VALID);
    }

    @Override
    public boolean completeChange(Ticket changedTicket) {
        return tickets.update(Wrappers.<TicketPO>lambdaUpdate().
                eq(TicketPO::getId, changedTicket.id()).
                eq(TicketPO::getStatus, Ticket.STATUS_CHANGING).
                eq(TicketPO::getChangeCount, changedTicket.changeCount() - 1).
                set(TicketPO::getStatus, Ticket.STATUS_VALID).
                set(TicketPO::getChangeCount, changedTicket.changeCount()).
                set(TicketPO::getShowTimeId, changedTicket.showTimeId()).
                set(TicketPO::getShowTime, changedTicket.showTime()).
                set(TicketPO::getCategoryId, changedTicket.categoryId()).
                set(TicketPO::getCategoryName, changedTicket.categoryName() == null ? "" : changedTicket.categoryName()).
                set(TicketPO::getSeatNo, changedTicket.seatNo()).
                set(TicketPO::getSeatInfo, changedTicket.seatInfo() == null ? "" : changedTicket.seatInfo()).
                set(TicketPO::getPrice, changedTicket.price())) > 0;
    }

    @Override
    public boolean markUsed(Long ticketId, LocalDateTime usedAt) {
        return tickets.update(Wrappers.<TicketPO>lambdaUpdate().
                eq(TicketPO::getId, ticketId).
                eq(TicketPO::getStatus, Ticket.STATUS_VALID).
                set(TicketPO::getStatus, Ticket.STATUS_USED).
                set(TicketPO::getUsedAt, usedAt)) > 0;
    }

    @Override
    public boolean revokeUsed(Long ticketId) {
        return tickets.update(Wrappers.<TicketPO>lambdaUpdate().
                eq(TicketPO::getId, ticketId).
                eq(TicketPO::getStatus, Ticket.STATUS_USED).
                set(TicketPO::getStatus, Ticket.STATUS_VALID).
                set(TicketPO::getUsedAt, null)) > 0;
    }

    private Ticket toDomain(TicketPO po) {
        return new Ticket(po.getId(), po.getTicketCode(), po.getOrderNumber(), po.getTicketUserId(), po.getUserId(),
                po.getProgramId(), po.getShowTimeId(), po.getCategoryId(), po.getCategoryName(), po.getProgramTitle(),
                po.getVenueName(), po.getShowTime(), po.getSeatNo(), po.getSeatInfo(), po.getPrice(),
                po.getHolderName(), po.getIdType(), po.getIdLast4(), po.getIdHash(), po.getStatus(),
                po.getChangeCount(), po.getIssuedAt(), po.getUsedAt(), po.getRefundedAt());
    }

    private TicketPO toPO(Ticket ticket) {
        TicketPO po = new TicketPO();
        po.setId(ticket.id());
        po.setTicketCode(ticket.ticketCode());
        po.setOrderNumber(ticket.orderNumber());
        po.setTicketUserId(ticket.ticketUserId());
        po.setUserId(ticket.userId());
        po.setProgramId(ticket.programId());
        po.setShowTimeId(ticket.showTimeId());
        po.setCategoryId(ticket.categoryId());
        po.setCategoryName(ticket.categoryName() == null ? "" : ticket.categoryName());
        po.setProgramTitle(ticket.programTitle() == null ? "" : ticket.programTitle());
        po.setVenueName(ticket.venueName() == null ? "" : ticket.venueName());
        po.setShowTime(ticket.showTime());
        po.setSeatNo(ticket.seatNo());
        po.setSeatInfo(ticket.seatInfo() == null ? "" : ticket.seatInfo());
        po.setPrice(ticket.price());
        po.setHolderName(ticket.holderName() == null ? "" : ticket.holderName());
        po.setIdType(ticket.idType() == null ? 1 : ticket.idType());
        po.setIdLast4(ticket.idLast4() == null ? "" : ticket.idLast4());
        po.setIdHash(ticket.idHash());
        po.setStatus(ticket.status());
        po.setChangeCount(ticket.changeCount() == null ? 0 : ticket.changeCount());
        po.setIssuedAt(ticket.issuedAt());
        po.setUsedAt(ticket.usedAt());
        po.setRefundedAt(ticket.refundedAt());
        po.setVersion(0);
        return po;
    }
}
