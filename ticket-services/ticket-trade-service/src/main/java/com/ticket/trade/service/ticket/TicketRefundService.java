package com.ticket.trade.service.ticket;

import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.rule.ticket.TicketRefundPolicy;

public interface TicketRefundService {

    TicketRefund requestRefund(String ticketCode, Long userId);

    TicketRefund getOwnedRefund(String refundNo, Long userId);

    TicketRefundPolicy.RefundQuote quoteRefund(String ticketCode, Long userId);

    void process(TicketRefund refund);
}
