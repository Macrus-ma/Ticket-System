package com.ticket.trade.service.impl.order;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.rule.order.OrderStateMachine;
import com.ticket.trade.service.order.OrderRefundNotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 支付服务的整单退款通知，已退款或已取消的订单按幂等成功处理。 */
@Service
@RequiredArgsConstructor
public class OrderRefundNotificationServiceImpl implements OrderRefundNotificationService {

    private final OrderAccess orderAccess;
    private final OrderPersistenceService orderPersistenceService;

    @Override
    public void markRefunded(String orderNumber) {
        Order order = orderAccess.requireOrder(orderNumber);
        if (order.getStatus() == OrderStatus.REFUNDED || order.getStatus() == OrderStatus.CANCEL) {
            return;
        }
        OrderStateMachine.requireTransition(order.getStatus(), OrderStatus.REFUNDED);
        if (!orderPersistenceService.markRefunded(order)
                && orderAccess.requireOrder(orderNumber).getStatus() != OrderStatus.REFUNDED) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单状态已变化，无法退款");
        }
    }
}
