package com.ticket.ticket.domain.repository;

import com.ticket.common.core.api.PageResult;
import com.ticket.ticket.domain.model.Ticket;

import java.util.List;
import java.util.Optional;

/**
 * 电子票仓储。
 */
public interface TicketRepository {

    List<Ticket> findByOrderNumber(String orderNumber);

    Optional<Ticket> findByTicketCode(String ticketCode);

    void insert(Ticket ticket);

    PageResult<Ticket> pageByUser(Long userId, Integer status, int page, int size);
}
