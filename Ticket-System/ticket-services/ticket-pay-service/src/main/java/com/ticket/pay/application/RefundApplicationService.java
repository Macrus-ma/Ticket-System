package com.ticket.pay.application;

import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.application.support.PaymentChannelRegistry;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.channel.RefundResult;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.domain.repository.RefundBillRepository;
import com.ticket.pay.infrastructure.persistence.mapper.RefundBillMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Service
public class RefundApplicationService {

    private static final Logger log = LoggerFactory.getLogger(RefundApplicationService.class);
    private final PayBillRepository payments;
    private final RefundBillRepository refunds;
    private final RefundBillMapper retry;
    private final RefundPersistenceService persistence;
    private final PaymentChannelRegistry channels;

    public RefundApplicationService(PayBillRepository payments, RefundBillRepository refunds, RefundBillMapper retry,
                                    RefundPersistenceService persistence, PaymentChannelRegistry channels) {
        this.payments = payments;
        this.refunds = refunds;
        this.retry = retry;
        this.persistence = persistence;
        this.channels = channels;
    }

    public RefundBill refund(RefundCommand command) {
        if (command == null || command.orderNumber() == null || command.orderNumber().isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "退款订单号不能为空");
        }
        String number = command.orderNumber();
        PayBill payment = payments.findByOrderNumber(number);
        if (payment == null) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "支付单不存在，无法退款");
        }
        RefundBill existing = refunds.findByOrderNumber(number);
        BigDecimal amount = command.amount() == null
                ? (existing == null ? payment.getAmount() : existing.getAmount()) : command.amount();
        if (amount.signum() <= 0 || amount.compareTo(payment.getAmount()) > 0) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "退款金额必须在 0 到支付金额之间");
        }
        if (existing == null) {
            if (payment.getStatus() != PayStatus.PAID) {
                throw new BusinessException(ResultCode.REFUND_FAILED, "只有已支付的订单可以退款");
            }
            RefundBill refund = new RefundBill();
            refund.setOutOrderNo("R" + number);
            refund.setPayBillId(payment.getId());
            refund.setOrderNumber(number);
            refund.setAmount(amount);
            refund.setStatus(RefundBill.STATUS_PROCESSING);
            refund.setReason(command.reason());
            try {
                refunds.save(refund);
                existing = refund;
            } catch (DuplicateKeyException e) {
                existing = refunds.findByOrderNumber(number);
                if (existing == null) {
                    throw e;
                }
            }
        }
        if (existing.getAmount().compareTo(amount) != 0) {
            throw new BusinessException(ResultCode.CONFLICT, "同一退款单不能更换金额");
        }
        process(existing, payment);
        return refunds.findByOrderNumber(number);
    }

    public RefundBill findByOrderNumber(String orderNumber) {
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "订单号不能为空");
        }
        return refunds.findByOrderNumber(orderNumber);
    }

    @Scheduled(fixedDelayString = "${ticket.pay.refund-retry-interval-ms:1000}")
    public void retryRefunds() {
        for (String orderNumber : retry.findDue(LocalDateTime.now())) {
            process(refunds.findByOrderNumber(orderNumber), payments.findByOrderNumber(orderNumber));
        }
    }

    private void process(RefundBill refund, PayBill payment) {
        LocalDateTime now = LocalDateTime.now();
        String orderNumber = refund.getOrderNumber();
        if (refund.getStatus() != RefundBill.STATUS_PROCESSING
                || retry.claim(orderNumber, now, now.plusSeconds(15)) == 0) {
            return;
        }
        try {
            PaymentChannel channel = channels.resolve(payment.getChannel());
            // 每次发起前先按原退款号查单。上一次调用即使超时，成功结果仍可恢复。
            PaymentChannel.RefundQueryStatus status = channel.queryRefund(payment, refund.getOutOrderNo());
            if (status == PaymentChannel.RefundQueryStatus.PENDING) {
                return;
            }
            if (status == PaymentChannel.RefundQueryStatus.NOT_FOUND) {
                RefundResult result = channel.refund(payment, refund.getOutOrderNo(), refund.getAmount());
                if (!result.success()) {
                    refunds.markFailed(orderNumber, result.message());
                    return;
                }
            }
            persistence.confirmChannel(payment, LocalDateTime.now());
        } catch (RuntimeException e) {
            log.warn("退款结果待确认 orderNumber={} refundNumber={}", orderNumber, refund.getOutOrderNo(), e);
        }
    }
}
