package com.ticket.trade.entity.order;

import com.ticket.api.order.enums.OrderStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class OrderPaymentTest {

    @Test
    @DisplayName("仅待支付订单可发起支付，截止时间不包含等于时刻")
    void requiresUnpaidOrderAndExclusiveDeadline() {
        LocalDateTime deadline = LocalDateTime.of(2030, 1, 1, 10, 0);
        int unpaid = OrderStatus.NO_PAY.getCode();
        assertThat(OrderStatus.canStartPayment(unpaid, deadline, deadline.minusNanos(1))).isTrue();
        assertThat(OrderStatus.canStartPayment(unpaid, deadline, deadline)).isFalse();
        assertThat(OrderStatus.canStartPayment(unpaid, deadline, deadline.plusNanos(1))).isFalse();
        assertThat(OrderStatus.canStartPayment(unpaid, null, deadline)).isTrue();
        assertThat(OrderStatus.canStartPayment(null, null, deadline)).isFalse();
        assertThat(OrderStatus.canStartPayment(OrderStatus.CANCEL.getCode(), null, deadline)).isFalse();
        assertThat(OrderStatus.canStartPayment(OrderStatus.PAID.getCode(), null, deadline)).isFalse();
        assertThat(OrderStatus.canStartPayment(OrderStatus.REFUNDED.getCode(), null, deadline)).isFalse();
    }
}
