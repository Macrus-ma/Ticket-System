package com.ticket.trade.service.impl.order;

import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.rule.order.OrderStateMachine;
import com.ticket.trade.service.order.OrderPaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/** 发起支付、核对支付回调并在订单入账的同一分片登记出票任务。 */
@Service
@RequiredArgsConstructor
public class OrderPaymentServiceImpl implements OrderPaymentService {

    /** 退票后收到重复支付通知，也不能再次出票。 */
    private static final Set<OrderStatus> PAYMENT_RECEIVED = EnumSet.of(
            OrderStatus.PAID, OrderStatus.REFUNDED, OrderStatus.PARTIALLY_REFUNDED);

    private final OrderAccess orderAccess;
    private final OrderPersistenceService orderPersistenceService;
    private final PayClient payClient;

    @Override
    public void markPaid(String orderNumber, OrderPaidCommand command) {
        if (!orderNumber.equals(command.orderNumber())) {
            throw new BusinessException(ResultCode.CONFLICT, "支付通知订单号不一致");
        }
        Order order = orderAccess.requireOrder(orderNumber);
        if (order.getTotalAmount().compareTo(command.payAmount()) != 0) {
            throw new BusinessException(ResultCode.CONFLICT, "实付金额与订单金额不一致");
        }
        if (PAYMENT_RECEIVED.contains(order.getStatus())) {
            return;
        }
        OrderStateMachine.requireTransition(order.getStatus(), OrderStatus.PAID);

        if (!orderPersistenceService.markPaid(order, command.payTime())) {
            verifyConcurrentPayment(orderNumber);
        }
    }

    private void verifyConcurrentPayment(String orderNumber) {
        Order latest = orderAccess.requireOrder(orderNumber);
        if (!PAYMENT_RECEIVED.contains(latest.getStatus())) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单状态已变化");
        }
    }

    /** 创建支付单（支付服务按 orderNumber 幂等，重复调用返回同一张支付单） */
    @Override
    public PayBillDTO createPayment(String orderNumber) {
        Order order = orderAccess.requireOwnedOrder(orderNumber);
        if (!OrderStatus.canStartPayment(order.getStatus().getCode(), order.getExpireAt(), LocalDateTime.now())) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "只有未过期的待支付订单可以发起支付");
        }
        String subject = order.getProgramTitle() == null || order.getProgramTitle().isBlank()
                ? "票务订单" : order.getProgramTitle();
        PayCreateCommand payment = new PayCreateCommand(orderNumber, order.getUserId(), order.getTotalAmount(), subject);
        return Objects.requireNonNull(RemoteResults.requireSuccess(payClient.createPayment(payment)),
                "支付服务成功响应缺少支付单数据");
    }
}
