package com.ticket.trade.service.order;

import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.api.pay.dto.PayBillDTO;

public interface OrderPaymentService {

    void markPaid(String orderNumber, OrderPaidCommand command);

    PayBillDTO createPayment(String orderNumber);
}
