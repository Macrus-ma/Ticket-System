package com.ticket.order.application;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderPage;
import com.ticket.order.domain.model.OrderRequest;
import com.ticket.order.infrastructure.persistence.mapper.OrderRequestMapper;
import com.ticket.order.domain.repository.OrderRepository;
import org.springframework.stereotype.Service;

/**
 * 订单查询应用服务。对外接口的归属校验放在这里，Controller 不做业务判断。
 */
@Service
public class OrderQueryService {

    private final OrderRepository orderRepository;

    private final OrderRequestMapper requests;

    public OrderQueryService(OrderRepository orderRepository, OrderRequestMapper requests) {
        this.orderRepository = orderRepository;
        this.requests = requests;
    }

    public Order getOrder(String orderNumber) {
        Order order = orderRepository.findByOrderNumber(orderNumber);
        if (order == null) {
            throw new BusinessException(ResultCode.ORDER_NOT_FOUND, "订单不存在");
        }
        return order;
    }

    /** 用户只能查看自己的订单 */
    public Order getOwnedOrder(String orderNumber, Long userId) {
        Order order = orderRepository.findByOrderNumber(orderNumber);
        if (order == null) {
            OrderRequest request = requests.findByNumber(orderNumber);
            if (request == null) {
                throw new BusinessException(ResultCode.ORDER_NOT_FOUND, "订单不存在");
            }
            order = request.pendingOrder();
        }
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的订单");
        }
        return order;
    }

    public OrderPage pageMine(Long userId, Integer status, int page, int size) {
        if (status != null) {
            validateStatus(status);
        }
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        return orderRepository.pageByUserId(userId, status, safePage, safeSize);
    }

    public Order getLatest(Long userId) {
        return orderRepository.findLatestByUserId(userId);
    }

    private void validateStatus(Integer status) {
        try {
            OrderStatus.of(status);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "订单状态参数不合法：" + status);
        }
    }
}
