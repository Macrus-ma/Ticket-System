package com.ticket.trade.service.order;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.trade.entity.order.Order;

import java.util.List;

public interface OrderReservationService {

    Order reserve(String orderNumber, OrderCreateCommand command, List<TicketUserDTO> ticketUsers);

    void release(String orderNumber, OrderCreateCommand command);
}
