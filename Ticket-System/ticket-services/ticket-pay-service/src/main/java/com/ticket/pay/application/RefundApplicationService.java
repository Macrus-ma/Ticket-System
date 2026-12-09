package com.ticket.pay.application;

import com.ticket.api.order.client.OrderClient;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.application.support.PaymentChannelRegistry;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.channel.RefundResult;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.domain.repository.RefundBillRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款应用服务。
 * 幂等链：d_refund_bill.order_number 唯一索引兜底 → 已存在退款单直接返回。
 * 顺序：渠道退款 → 事务内（插入退款单 + CAS 支付单 3→4）→ 通知订单服务 → 退款单置成功。
 * 渠道退款放最前面：渠道失败时本地什么都不改，避免本地显示已退款但用户没收到钱。
 */
@Service
public class RefundApplicationService {

    private static final Logger log = LoggerFactory.getLogger(RefundApplicationService.class);

    private final PayBillRepository payBillRepository;
    private final RefundBillRepository refundBillRepository;
    private final RefundPersistenceService refundPersistenceService;
    private final PaymentChannelRegistry channelRegistry;
    private final OrderClient orderClient;

    public RefundApplicationService(PayBillRepository payBillRepository,
                                    RefundBillRepository refundBillRepository,
                                    RefundPersistenceService refundPersistenceService,
                                    PaymentChannelRegistry channelRegistry,
                                    OrderClient orderClient) {
        this.payBillRepository = payBillRepository;
        this.refundBillRepository = refundBillRepository;
        this.refundPersistenceService = refundPersistenceService;
        this.channelRegistry = channelRegistry;
        this.orderClient = orderClient;
    }

    public RefundBill refund(RefundCommand command) {
        if (command == null || command.orderNumber() == null || command.orderNumber().isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "退款订单号不能为空");
        }
        String orderNumber = command.orderNumber();
        PayBill payBill = payBillRepository.findByOrderNumber(orderNumber);
        if (payBill == null) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "支付单不存在，无法退款");
        }

        RefundBill existing = refundBillRepository.findByOrderNumber(orderNumber);
        if (existing != null) {
            // 上次执行可能停在“退款单处理中”之后，这里补齐通知订单与置成功，保证重试可收敛
            if (existing.getStatus() != null && existing.getStatus() == RefundBill.STATUS_PROCESSING) {
                notifyOrderRefunded(payBill);
                refundPersistenceService.markSuccess(existing.getId(), LocalDateTime.now());
                existing.setStatus(RefundBill.STATUS_SUCCESS);
                existing.setRefundTime(LocalDateTime.now());
            }
            return existing;
        }

        if (payBill.getStatus() != PayStatus.PAID) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "只有已支付的订单可以退款");
        }
        BigDecimal amount = command.amount() == null ? payBill.getAmount() : command.amount();
        if (amount.signum() <= 0 || amount.compareTo(payBill.getAmount()) > 0) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "退款金额必须在 0 到支付金额之间");
        }

        PaymentChannel channel = channelRegistry.resolve(payBill.getChannel());
        RefundResult channelResult = channel.refund(payBill, amount);
        if (!channelResult.success()) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "渠道退款失败：" + channelResult.message());
        }

        RefundBill refundBill;
        try {
            refundBill = refundPersistenceService.createInProgress(payBill, amount, command.reason());
        } catch (DuplicateKeyException e) {
            // 并发退款：另一个请求已经写入退款单，直接返回它
            RefundBill duplicated = refundBillRepository.findByOrderNumber(orderNumber);
            if (duplicated != null) {
                return duplicated;
            }
            throw new BusinessException(ResultCode.REFUND_FAILED, "退款单已存在，请勿重复提交");
        }

        notifyOrderRefunded(payBill);
        refundPersistenceService.markSuccess(refundBill.getId(), LocalDateTime.now());
        refundBill.setStatus(RefundBill.STATUS_SUCCESS);
        refundBill.setRefundTime(LocalDateTime.now());
        log.info("退款完成 orderNumber={} refundNo={} amount={}", orderNumber, refundBill.getOutOrderNo(), amount);
        return refundBill;
    }

    /**
     * 对账用查询：按订单号查退款单，没有则返回 null。
     * 已退款订单必须能拿到“退款单成功”或“支付单已退款”之一作为证据，二者都没有会被对账标记为异常。
     */
    public RefundBill findByOrderNumber(String orderNumber) {
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "订单号不能为空");
        }
        return refundBillRepository.findByOrderNumber(orderNumber);
    }

    /**
     * 通知订单服务退款状态（订单服务负责 3→4 并释放库存）。
     * 通知失败不回滚退款：钱已经退回用户，订单状态由重试/对账收敛；
     * 订单已被取消（状态 2）时 CAS 3→4 本来就不会成功，属于预期分支，只记录日志。
     */
    private void notifyOrderRefunded(PayBill payBill) {
        try {
            Result<Void> result = orderClient.markRefunded(payBill.getOrderNumber());
            if (result == null) {
                log.error("通知订单服务退款失败：依赖服务无响应 orderNumber={}", payBill.getOrderNumber());
                return;
            }
            if (!result.isSuccess()) {
                log.warn("订单服务退款状态未生效 orderNumber={} code={} message={}",
                        payBill.getOrderNumber(), result.code(), result.message());
            }
        } catch (RuntimeException e) {
            log.error("通知订单服务退款异常 orderNumber={}", payBill.getOrderNumber(), e);
        }
    }
}
