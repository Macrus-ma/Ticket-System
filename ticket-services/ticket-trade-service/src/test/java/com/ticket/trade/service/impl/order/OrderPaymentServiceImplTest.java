package com.ticket.trade.service.impl.order;

import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.order.Order;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderPaymentServiceImplTest {

    private static final OrderPaidCommand NOTICE = new OrderPaidCommand(
            "ORDER-1", "TRADE-1", BigDecimal.TEN, LocalDateTime.of(2030, 1, 1, 12, 0));

    @Test
    void paymentNotificationDoesNotIssueTicketsTwice() {
        for (OrderStatus status : new OrderStatus[]{OrderStatus.PAID, OrderStatus.PARTIALLY_REFUNDED,
                OrderStatus.REFUNDED}) {
            OrderPaymentServiceImpl service = paymentService(status, BigDecimal.TEN);
            assertThatCode(() -> service.markPaid("ORDER-1", NOTICE)).doesNotThrowAnyException();
        }
    }

    @Test
    void validatesOrderNumberAndAmountEvenForDuplicateNotifications() {
        OrderPaymentServiceImpl service = paymentService(OrderStatus.PAID, BigDecimal.ONE);
        assertThatThrownBy(() -> service.markPaid("OTHER", NOTICE)).
                isInstanceOf(BusinessException.class).
                hasMessage("支付通知订单号不一致");
        assertThatThrownBy(() -> service.markPaid("ORDER-1", NOTICE)).
                isInstanceOf(BusinessException.class).
                hasMessage("实付金额与订单金额不一致");
    }

    @Test
    void rejectsPaymentAfterCancellation() {
        OrderPaymentServiceImpl service = paymentService(OrderStatus.CANCEL, BigDecimal.TEN);
        assertThatThrownBy(() -> service.markPaid("ORDER-1", NOTICE)).
                isInstanceOf(BusinessException.class).
                hasMessageContaining("不允许变更");
    }

    private OrderPaymentServiceImpl paymentService(OrderStatus status, BigDecimal amount) {
        OrderAccess access = new OrderAccess(null) {
            @Override
            Order requireOrder(String orderNumber) {
                return Order.builder().orderNumber(orderNumber).status(status).totalAmount(amount).build();
            }
        };
        // 这些分支都必须在写库和出票之前结束。
        return new OrderPaymentServiceImpl(access, null, null, null);
    }
}
