package com.ticket.trade.service.impl.order;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.rule.order.OrderStateMachine;
import com.ticket.trade.service.order.OrderCancellationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/** 用户取消订单。超时关单由后台任务按到期条件执行。 */
@Service
@RequiredArgsConstructor
public class OrderCancellationServiceImpl implements OrderCancellationService {

    private final OrderAccess orderAccess;
    private final OrderPersistenceService orderPersistenceService;

    @Override
    public void cancel(String orderNumber) {
        Order order = orderAccess.requireOwnedOrder(orderNumber);
        LocalDateTime now = LocalDateTime.now();
        OrderStateMachine.requireTransition(order.getStatus(), OrderStatus.CANCEL);
        if (!orderPersistenceService.cancel(order, now)) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单状态已变化，请刷新后重试");
        }
    }
}
