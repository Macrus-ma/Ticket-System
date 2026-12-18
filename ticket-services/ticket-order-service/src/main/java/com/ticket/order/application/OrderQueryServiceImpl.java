package com.ticket.order.application;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderPage;
import com.ticket.order.domain.model.OrderRequest;
import com.ticket.order.domain.repository.OrderRepository;
import com.ticket.order.infrastructure.persistence.mapper.OrderRequestMapper;
import com.ticket.order.application.OrderQueryService;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 订单查询应用服务。对外接口的归属校验放在这里，Controller 不做业务判断。
 */
@Service
public class OrderQueryServiceImpl implements OrderQueryService {

    private final OrderRepository orderRepository;

    private final OrderRequestMapper requests;

    public OrderQueryServiceImpl(OrderRepository orderRepository, OrderRequestMapper requests) {
        this.orderRepository = orderRepository;
        this.requests = requests;
    }

    @Override
    public Order getOrder(String orderNumber) {
        return orderRepository.findByOrderNumber(orderNumber).
                orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND));
    }

    /** 用户只能查看自己的订单；落库前（异步 pending）的订单从下单请求还原 */
    @Override
    public Order getOwnedOrder(String orderNumber, Long userId) {
        return requireOwned(orderNumber, userId, orderRepository.findByOrderNumber(orderNumber));
    }

    @Override
    public Order getOwnedStatus(String orderNumber, Long userId) {
        return requireOwned(orderNumber, userId, orderRepository.findStatusByOrderNumber(orderNumber));
    }

    private Order requireOwned(String orderNumber, Long userId, Optional<Order> persisted) {
        Order order = persisted.
                or(() -> requests.findByNumber(orderNumber).map(OrderRequest::pendingOrder)).
                orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND));
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的订单");
        }
        return order;
    }

    @Override
    public OrderPage pageMine(Long userId, Integer status, int page, int size) {
        if (status != null) {
            validateStatus(status);
        }
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        return orderRepository.pageByUserId(userId, status, safePage, safeSize);
    }

    /** 查询用户最近一笔订单；没有订单抛 ORDER_NOT_FOUND，由内部接口直接返回给调用方 */
    @Override
    public Order getLatest(Long userId) {
        return orderRepository.findLatestByUserId(userId).
                orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND, "该用户还没有订单"));
    }

    @Override
    public List<Order> listPaidOrders(LocalDateTime fromPayTime, LocalDateTime afterPayTime,
                                      String afterOrderNumber, int limit) {
        return orderRepository.findPaidAfter(fromPayTime, afterPayTime, afterOrderNumber,
                Math.min(Math.max(limit, 1), 200));
    }

    private void validateStatus(Integer status) {
        try {
            OrderStatus.of(status);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "订单状态参数不合法：" + status);
        }
    }
}
