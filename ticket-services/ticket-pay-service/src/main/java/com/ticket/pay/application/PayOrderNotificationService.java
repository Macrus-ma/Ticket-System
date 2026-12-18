package com.ticket.pay.application;

import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.infrastructure.persistence.mapper.PayOrderNotificationMapper;
import com.ticket.pay.application.RefundService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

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
            try {
                tracing.run(task.traceparent(), "pay.order-notification", () -> deliver(task.orderNumber(), task.operation()));
            } catch (RuntimeException e) {
                log.warn("支付通知调度失败 orderNumber={} operation={}", task.orderNumber(), task.operation(), e);
            }
        }
    }

    /** 立即通知和定时重试共用认领逻辑。未成功处理的通知保留在任务表中。 */
    public void deliver(String orderNumber, String operation) {
        LocalDateTime now = LocalDateTime.now();
        try {
            if (notifications.claim(orderNumber, operation, now, now.plusSeconds(15)) == 0) {
                return;
            }
            switch (operation) {
                case REFUNDED -> {
                    RemoteResults.requireSuccess(orders.markRefunded(orderNumber));
                    persistence.acknowledgeRefund(orderNumber);
                }
                case PAID -> notifyPaid(orderNumber);
                default -> throw new IllegalStateException("未知订单通知类型 " + operation);
            }
        } catch (RuntimeException e) {
            log.warn("支付通知等待重试 orderNumber={} operation={}", orderNumber, operation, e);
        }
    }

    private void notifyPaid(String orderNumber) {
        PayBill payment = payments.findByOrderNumber(orderNumber).
                orElseThrow(() -> new IllegalStateException("支付通知找不到支付单"));
        OrderPaidCommand command = new OrderPaidCommand(orderNumber, payment.getTradeNumber(),
                payment.getAmount(), payment.getPayTime());
        Result<Void> result = orders.markPaid(orderNumber, command);
        if (result != null && result.code() == ResultCode.ORDER_STATUS_INVALID.getCode()) {
            // 关单或支付超时。先持久化原路退款申请，再确认支付通知。
            refunds.refund(new RefundCommand(orderNumber, null, "订单已取消或支付超时，自动退款"));
        } else {
            RemoteResults.requireSuccess(result);
        }
        notifications.acknowledge(orderNumber, PAID);
    }
}
