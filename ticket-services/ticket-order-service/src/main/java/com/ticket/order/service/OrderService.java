package com.ticket.order.service;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.order.domain.model.Order;

public interface OrderService {

    Order create(OrderCreateCommand command);

    void cancel(String orderNumber);

    void markPaid(String orderNumber, OrderPaidCommand command);

    void markRefunded(String orderNumber);

    PayBillDTO createPayment(String orderNumber);
}
