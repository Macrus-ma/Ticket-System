package com.ticket.trade.service.order;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.trade.entity.order.Order;

public interface OrderReservationService {

    Order reserve(String orderNumber, OrderCreateCommand command);

    void release(String orderNumber, OrderCreateCommand command);
}
