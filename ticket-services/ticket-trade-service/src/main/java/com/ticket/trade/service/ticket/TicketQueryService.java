package com.ticket.trade.service.ticket;

import com.ticket.common.core.api.PageResult;
import com.ticket.trade.entity.ticket.Ticket;

public interface TicketQueryService {

    PageResult<Ticket> listMine(Long userId, Integer status, int page, int size);

    Ticket getOwned(String ticketCode, Long userId);

    boolean hasTickets(String orderNumber);
}
