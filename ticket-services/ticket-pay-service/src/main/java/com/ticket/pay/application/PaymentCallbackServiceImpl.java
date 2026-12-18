package com.ticket.pay.application;

import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.application.MockCallbackCommand;
import com.ticket.pay.application.PayOrderNotificationService;
import com.ticket.pay.application.RefundPersistenceService;
import com.ticket.pay.application.support.PaymentChannelRegistry;
import com.ticket.pay.domain.channel.PayCallbackRequest;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.application.PaymentCallbackService;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
public class PaymentCallbackServiceImpl implements PaymentCallbackService {

    private final PayBillRepository payments;
    private final PaymentChannelRegistry channels;
    private final RefundPersistenceService persistence;
    private final PayOrderNotificationService notifications;

    public PaymentCallbackServiceImpl(PayBillRepository payments, PaymentChannelRegistry channels,
                                             RefundPersistenceService persistence,
                                             PayOrderNotificationService notifications) {
        this.payments = payments;
        this.channels = channels;
        this.persistence = persistence;
        this.notifications = notifications;
    }

    @Override
    public void handleMockCallback(MockCallbackCommand request) {
        PayBill payment = payments.findByOutOrderNo(request.outOrderNo()).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "支付单不存在"));
        if (!"MOCK".equals(payment.getChannel())) {
            throw new BusinessException(ResultCode.PAY_FAILED, "支付单与回调渠道不匹配");
        }
        PaymentChannel channel = channels.resolve(payment.getChannel());
        if (!channel.verifyCallback(new PayCallbackRequest(request.outOrderNo(), request.tradeNumber(),
                request.amount(), payment.getChannel()))) {
            throw new BusinessException(ResultCode.PAY_FAILED, "支付回调校验失败：金额与支付单不一致");
        }
        if (payment.getStatus() == PayStatus.NO_PAY) {
            persistence.confirmPayment(payment, request.tradeNumber(), LocalDateTime.now());
        }
        notifications.deliver(payment.getOrderNumber(), PayOrderNotificationService.PAID);
    }
}
