package com.ticket.order.domain.service;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;

/**
 * 订单状态机。只放行规格里定义的合法流转，其余一律抛 ORDER_STATUS_INVALID，
 * 让调用方（支付服务、前端）能通过错误码判断是“重复回调”还是“状态已变化”。
 */
public final class OrderStateMachine {

    private OrderStateMachine() {
    }

    public static void requireTransition(OrderStatus from, OrderStatus to) {
        boolean allowed = switch (to) {
            case CANCEL -> from == OrderStatus.NO_PAY;
            case PAID -> from == OrderStatus.NO_PAY;
            case REFUNDED -> from == OrderStatus.PAID || from == OrderStatus.PARTIALLY_REFUNDED;
            case PARTIALLY_REFUNDED -> from == OrderStatus.PAID || from == OrderStatus.PARTIALLY_REFUNDED;
            case NO_PAY -> false;
        };
        if (!allowed) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID,
                    "订单当前状态[" + from.getDescription() + "]不允许变更为[" + to.getDescription() + "]");
        }
    }
}
