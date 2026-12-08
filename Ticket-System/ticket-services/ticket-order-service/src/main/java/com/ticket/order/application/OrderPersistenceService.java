package com.ticket.order.application;

import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.repository.OrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 订单落库事务边界。
 * 单独抽一个 Bean 是因为事务只能包住三张表的写入，
 * 外部的 Redis、Feign 调用不能放进事务里，否则长事务会拖垮连接池。
 */
@Service
public class OrderPersistenceService {

    private final OrderRepository orderRepository;

    public OrderPersistenceService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Transactional(rollbackFor = Exception.class)
    public void save(Order order) {
        orderRepository.save(order);
    }
}
