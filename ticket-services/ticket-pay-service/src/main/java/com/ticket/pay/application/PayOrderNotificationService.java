package com.ticket.pay.application;

import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.infrastructure.persistence.mapper.PayOrderNotificationMapper;
import com.ticket.pay.service.RefundService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Optional;

@Service
public class PayOrderNotificationService {

    public static final String PAID = "PAID";
    public static final String REFUNDED = "REFUNDED";
    private static final Logger log = LoggerFactory.getLogger(PayOrderNotificationService.class);

    private final PayOrderNotificationMapper notifications;
    private final PayBillRepository payments;
    private final OrderClient orders;
    private final RefundService refunds;
    private final RefundPersistenceService persistence;
    private final TaskTracing tracing;

    public PayOrderNotificationService(PayOrderNotificationMapper notifications, PayBillRepository payments,
                                       OrderClient orders, RefundService refunds,
                                       RefundPersistenceService persistence, TaskTracing tracing) {
        this.notifications = notifications;
        this.payments = payments;
        this.orders = orders;
        this.refunds = refunds;
        this.persistence = persistence;
        this.tracing = tracing;
    }

    @Scheduled(fixedDelayString = "${ticket.pay.notify-interval-ms:1000}")
    public void dispatch() {
        for (PayOrderNotificationMapper.Notification task : notifications.findDue(LocalDateTime.now())) {
            tracing.run(task.traceparent(), "pay.order-notification", () -> deliver(task.orderNumber(), task.operation()));
        }
    }

    public void deliver(String orderNumber, String operation) {
        LocalDateTime now = LocalDateTime.now();
        if (notifications.claim(orderNumber, operation, now, now.plusSeconds(15)) == 0) {
            return;
        }
        try {
            if (REFUNDED.equals(operation)) {
                Result<Void> result = orders.markRefunded(orderNumber);
                if (result == null) {
                    log.warn("订单服务无响应，退款通知等待重试 orderNumber={}", orderNumber);
                    return;
                }
                if (result.isSuccess()) {
                    persistence.acknowledgeRefund(orderNumber);
                }
                return;
            }

            Optional<PayBill> payment = payments.findByOrderNumber(orderNumber);
            if (payment.isEmpty()) {
                // 支付单缺失属于脏数据，重试也无法恢复，直接放弃本轮
                log.warn("支付通知找不到支付单，放弃本轮 orderNumber={}", orderNumber);
                return;
            }
            Result<Void> result = orders.markPaid(orderNumber, new OrderPaidCommand(orderNumber,
                    payment.get().getTradeNumber(), payment.get().getAmount(), payment.get().getPayTime()));
            if (result == null) {
                log.warn("订单服务无响应，支付通知等待重试 orderNumber={}", orderNumber);
                return;
            }
            if (result.isSuccess()) {
                notifications.acknowledge(orderNumber, PAID);
            } else if (result.code() == ResultCode.ORDER_STATUS_INVALID.getCode()) {
                // 关单赢得 CAS。先确保原路退款申请已持久化，再确认支付通知。
                refunds.refund(new RefundCommand(orderNumber, null, "订单已取消，自动退款"));
                notifications.acknowledge(orderNumber, PAID);
            }
        } catch (RuntimeException e) {
            log.warn("支付通知等待重试 orderNumber={} operation={}", orderNumber, operation, e);
        }
    }
}
