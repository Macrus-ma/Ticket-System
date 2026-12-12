package com.ticket.pay.application;

import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.domain.repository.RefundBillRepository;
import com.ticket.pay.infrastructure.persistence.mapper.PayOrderNotificationMapper;
import com.ticket.pay.infrastructure.persistence.mapper.RefundBillMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
public class RefundPersistenceService {

    private final PayBillRepository payments;
    private final RefundBillRepository refunds;
    private final PayOrderNotificationMapper notifications;
    private final RefundBillMapper mapper;
    private final TaskTracing tracing;

    public RefundPersistenceService(PayBillRepository payments, RefundBillRepository refunds,
                                    PayOrderNotificationMapper notifications, RefundBillMapper mapper, TaskTracing tracing) {
        this.payments = payments;
        this.refunds = refunds;
        this.notifications = notifications;
        this.mapper = mapper;
        this.tracing = tracing;
    }

    @Transactional
    public void confirmChannel(PayBill bill, LocalDateTime now) {
        if (!refunds.markSuccess(bill.getOrderNumber(), now)) {
            return;
        }
        if (bill.getStatus() != PayStatus.REFUNDED && !payments.markRefunded(bill.getOutOrderNo())) {
            throw new IllegalStateException("无法将支付单标记为已退款");
        }
        notifications.enqueue(bill.getOrderNumber(), PayOrderNotificationService.REFUNDED, now, tracing.capture());
    }

    @Transactional
    public void acknowledgeRefund(String orderNumber) {
        mapper.confirmOrderSync(orderNumber);
        notifications.acknowledge(orderNumber, PayOrderNotificationService.REFUNDED);
    }

    @Transactional
    public boolean confirmPayment(PayBill bill, String tradeNumber, LocalDateTime now) {
        if (!payments.markPaid(bill.getOutOrderNo(), tradeNumber, now)) {
            return false;
        }
        notifications.enqueue(bill.getOrderNumber(), PayOrderNotificationService.PAID, now, tracing.capture());
        return true;
    }
}
