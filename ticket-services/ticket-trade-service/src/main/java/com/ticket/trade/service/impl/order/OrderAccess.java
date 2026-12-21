package com.ticket.trade.service.impl.order;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.repository.order.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 统一订单存在性与归属校验，内部回调不依赖用户登录态。 */
@Component
@RequiredArgsConstructor
public class OrderAccess {

    private final OrderRepository orderRepository;

    Order requireOwnedOrder(String orderNumber) {
        Long userId = UserContext.requireUserId();
        Order order = requireOrder(orderNumber);
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权操作他人的订单");
        }
        return order;
    }

    Order requireOrder(String orderNumber) {
        return orderRepository.findByOrderNumber(orderNumber).
                orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND));
    }
}
