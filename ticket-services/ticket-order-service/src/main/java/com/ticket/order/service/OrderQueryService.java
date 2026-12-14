package com.ticket.order.service;

import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderPage;

public interface OrderQueryService {

    Order getOrder(String orderNumber);

    Order getOwnedOrder(String orderNumber, Long userId);

    Order getOwnedStatus(String orderNumber, Long userId);

    OrderPage pageMine(Long userId, Integer status, int page, int size);

    Order getLatest(Long userId);
}
