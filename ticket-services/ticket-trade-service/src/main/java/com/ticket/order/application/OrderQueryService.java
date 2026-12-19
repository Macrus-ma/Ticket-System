package com.ticket.order.application;

import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderPage;

import java.time.LocalDateTime;
import java.util.List;

public interface OrderQueryService {

    Order getOrder(String orderNumber);

    Order getOwnedOrder(String orderNumber, Long userId);

    Order getOwnedStatus(String orderNumber, Long userId);

    OrderPage pageMine(Long userId, Integer status, int page, int size);

    Order getLatest(Long userId);

    /** 按支付时间游标查询已支付订单，供票务补票与出票超时检查 */
    List<Order> listPaidOrders(LocalDateTime fromPayTime, LocalDateTime afterPayTime,
                               String afterOrderNumber, int limit);
}
