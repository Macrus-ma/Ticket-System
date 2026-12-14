package com.ticket.pay.service.impl;

import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.application.RefundPersistenceService;
import com.ticket.pay.application.support.PaymentChannelRegistry;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.channel.RefundResult;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.domain.repository.RefundBillRepository;
import com.ticket.pay.infrastructure.persistence.mapper.RefundBillMapper;
import com.ticket.pay.service.RefundService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

@Service
public class RefundServiceImpl implements RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundServiceImpl.class);
    private final PayBillRepository payments;
    private final RefundBillRepository refunds;
    private final RefundBillMapper retry;
    private final RefundPersistenceService persistence;
    private final PaymentChannelRegistry channels;

    public RefundServiceImpl(PayBillRepository payments, RefundBillRepository refunds, RefundBillMapper retry,
                             RefundPersistenceService persistence, PaymentChannelRegistry channels) {
        this.payments = payments;
        this.refunds = refunds;
        this.retry = retry;
        this.persistence = persistence;
        this.channels = channels;
    }

    /** 发起退款：orderNumber 非空已由入口 @Valid 保证，金额与支付单的关系是业务规则、在这里校验 */
    @Override
    public RefundBill refund(RefundCommand command) {
        String number = command.orderNumber();
        PayBill payment = payments.findByOrderNumber(number).
                orElseThrow(() -> new BusinessException(ResultCode.REFUND_FAILED, "支付单不存在，无法退款"));
        return refund(command, payment);
    }

    @Override
    public RefundBill refundOwned(RefundCommand command) {
        Long userId = UserContext.requireUserId();
        PayBill payment = payments.findByOrderNumber(command.orderNumber()).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "支付单不存在"));
        if (!userId.equals(payment.getUserId())) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权退还他人的订单");
        }
        return refund(command, payment);
    }

    private RefundBill refund(RefundCommand command, PayBill payment) {
        String number = command.orderNumber();
        // 退款成功会释放整单库存，同一订单也只能创建一张退款单。
        BigDecimal paid = payment.getAmount();
        if (paid.signum() <= 0 || (command.amount() != null && paid.compareTo(command.amount()) != 0)) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "仅支持整单全额退款");
        }
        RefundBill refund = refunds.findByOrderNumber(number).
                orElseGet(() -> createRefund(payment, command.reason()));
        if (refund.getAmount().compareTo(paid) != 0) {
            throw new BusinessException(ResultCode.CONFLICT, "同一退款单不能更换金额");
        }
        process(refund, payment);
        // 重查返回最新状态：process 可能已把退款单推进到成功/失败
        return refunds.findByOrderNumber(number).
                orElseThrow(() -> new IllegalStateException("退款单落库后查询不到 orderNumber=" + number));
    }

    private RefundBill createRefund(PayBill payment, String reason) {
        if (payment.getStatus() != PayStatus.PAID) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "只有已支付的订单可以退款");
        }
        String number = payment.getOrderNumber();
        RefundBill refund = new RefundBill();
        refund.setOutOrderNo("R" + number);
        refund.setPayBillId(payment.getId());
        refund.setOrderNumber(number);
        refund.setAmount(payment.getAmount());
        refund.setStatus(RefundBill.STATUS_PROCESSING);
        refund.setReason(reason);
        try {
            refunds.save(refund);
            return refund;
        } catch (DuplicateKeyException e) {
            return refunds.findByOrderNumber(number).orElseThrow(() -> e);
        }
    }

    @Override
    public Optional<RefundBill> findByOrderNumber(String orderNumber) {
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "订单号不能为空");
        }
        return refunds.findByOrderNumber(orderNumber);
    }

    @Scheduled(fixedDelayString = "${ticket.pay.refund-retry-interval-ms:1000}")
    public void retryRefunds() {
        for (String orderNumber : retry.findDue(LocalDateTime.now())) {
            try {
                retryRefund(orderNumber);
            } catch (RuntimeException e) {
                log.warn("本次退款重试失败 orderNumber={}", orderNumber, e);
            }
        }
    }

    private void retryRefund(String orderNumber) {
        Optional<RefundBill> refund = refunds.findByOrderNumber(orderNumber);
        Optional<PayBill> payment = payments.findByOrderNumber(orderNumber);
        if (refund.isEmpty() || payment.isEmpty()) {
            log.warn("退款重试数据不完整，跳过本轮 orderNumber={}", orderNumber);
            return;
        }
        process(refund.get(), payment.get());
    }

    private void process(RefundBill refund, PayBill payment) {
        LocalDateTime now = LocalDateTime.now();
        String orderNumber = refund.getOrderNumber();
        if (refund.getStatus() != RefundBill.STATUS_PROCESSING
                || retry.claim(orderNumber, now, now.plusSeconds(15)) == 0) {
            return;
        }
        try {
            if (payment.getAmount().compareTo(refund.getAmount()) != 0) {
                log.error("历史退款金额与实付金额不符，暂停自动处理，请人工核对 orderNumber={}", orderNumber);
                return;
            }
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
