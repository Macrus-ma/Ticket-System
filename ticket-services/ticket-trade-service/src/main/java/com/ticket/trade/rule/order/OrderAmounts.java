package com.ticket.trade.rule.order;

import com.ticket.trade.entity.order.Order;

import java.math.BigDecimal;

public final class OrderAmounts {

    private OrderAmounts() {
    }

    /** 净实付：初始订单实付 + 改签补款成功 - 改签退差成功；退款上限与全退判定都以它为准 */
    public static BigDecimal netPaidAmount(Order order) {
        BigDecimal base = order.getTotalAmount() == null ? BigDecimal.ZERO : order.getTotalAmount();
        BigDecimal supplement = order.getChangeSupplementAmount() == null ? BigDecimal.ZERO : order.getChangeSupplementAmount();
        BigDecimal changeRefund = order.getChangeRefundAmount() == null ? BigDecimal.ZERO : order.getChangeRefundAmount();
        return base.add(supplement).subtract(changeRefund);
    }
}
