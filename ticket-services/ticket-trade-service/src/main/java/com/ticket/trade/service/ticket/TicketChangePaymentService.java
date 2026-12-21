package com.ticket.trade.service.ticket;

import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.trade.entity.ticket.TicketChange;

public interface TicketChangePaymentService {

    PayBillDTO queryPayBill(TicketChange change);

    void pollPendingPay(TicketChange change);
}
