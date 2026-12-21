package com.ticket.trade.service.ticket;

import com.ticket.trade.entity.ticket.TicketChange;

public interface TicketChangeRefundService {

    void processRefund(TicketChange change);
}
