package com.ticket.trade.service.order;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.trade.dto.order.OrderAdmissionContext;
import com.ticket.trade.entity.order.Order;

public interface OrderCreationService {

    Order create(OrderCreateCommand command);

    Order create(OrderCreateCommand command, OrderAdmissionContext context);

    void retryRequests();
}
