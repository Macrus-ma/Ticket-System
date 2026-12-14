package com.ticket.order.domain.model;

import com.ticket.api.order.enums.OrderStatus;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderPaymentTest {

    @Test
    void requiresUnpaidOrderAndExclusiveDeadline() {
        LocalDateTime deadline = LocalDateTime.of(2030, 1, 1, 10, 0);
        int unpaid = OrderStatus.NO_PAY.getCode();
        assertTrue(OrderStatus.canStartPayment(unpaid, deadline, deadline.minusNanos(1)));
        assertFalse(OrderStatus.canStartPayment(unpaid, deadline, deadline));
        assertFalse(OrderStatus.canStartPayment(unpaid, deadline, deadline.plusNanos(1)));
        assertTrue(OrderStatus.canStartPayment(unpaid, null, deadline));
        assertFalse(OrderStatus.canStartPayment(null, null, deadline));
        assertFalse(OrderStatus.canStartPayment(OrderStatus.CANCEL.getCode(), null, deadline));
        assertFalse(OrderStatus.canStartPayment(OrderStatus.PAID.getCode(), null, deadline));
        assertFalse(OrderStatus.canStartPayment(OrderStatus.REFUNDED.getCode(), null, deadline));
    }
}
