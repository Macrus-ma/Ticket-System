package com.ticket.pay.application;

import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.redis.lock.DistributedLock;
import com.ticket.pay.application.support.PaymentChannelRegistry;
import com.ticket.pay.domain.channel.PayCallbackRequest;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 支付回调应用服务。
 * 顺序：幂等短路 → 渠道验签+金额校验 → CAS 支付单 1→3 → 通知订单服务 1→3。
 * 订单已取消时通知会返回 ORDER_STATUS_INVALID，此时走退款流程，钱不会停在平台。
 */
@Service
public class PaymentCallbackApplicationService {

    private static final Logger log = LoggerFactory.getLogger(PaymentCallbackApplicationService.class);

    private final PayBillRepository payBillRepository;
    private final PaymentChannelRegistry channelRegistry;
    private final OrderClient orderClient;
    private final RefundApplicationService refundApplicationService;

    public PaymentCallbackApplicationService(PayBillRepository payBillRepository,
                                             PaymentChannelRegistry channelRegistry,
                                             OrderClient orderClient,
                                             RefundApplicationService refundApplicationService) {
        this.payBillRepository = payBillRepository;
        this.channelRegistry = channelRegistry;
        this.orderClient = orderClient;
        this.refundApplicationService = refundApplicationService;
    }

    /** 同一支付单的回调可能被渠道重复投递，按支付单号加锁串行处理，幂等判断不再有并发窗口 */
    @DistributedLock(key = "'pay:callback:' + (#request == null ? 'unknown' : #request.outOrderNo())",
            leaseMillis = 10_000, waitMillis = 3_000)
    public void handleMockCallback(MockCallbackCommand request) {
        if (request == null || request.outOrderNo() == null || request.outOrderNo().isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "回调缺少支付单号 outOrderNo");
        }
        PayBill payBill = payBillRepository.findByOutOrderNo(request.outOrderNo());
        if (payBill == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "支付单不存在");
        }
        if (payBill.getStatus() == PayStatus.PAID) {
            // 重复回调：上次可能没通知成功，这里补一次幂等通知，避免订单永远停在待支付
            notifyOrderPaid(payBill, request.tradeNumber(), payBill.getPayTime());
            return;
        }
        if (payBill.getStatus() != PayStatus.NO_PAY) {
            // 已关闭/已退款：回调直接视为成功，不产生副作用
            return;
        }

        PaymentChannel channel = channelRegistry.resolve(payBill.getChannel());
        PayCallbackRequest callback = new PayCallbackRequest(
                request.outOrderNo(), request.tradeNumber(), request.amount(), payBill.getChannel());
        if (!channel.verifyCallback(callback)) {
            throw new BusinessException(ResultCode.PAY_FAILED, "支付回调校验失败：金额与支付单不一致");
        }

        LocalDateTime payTime = LocalDateTime.now();
        if (!payBillRepository.markPaid(payBill.getOutOrderNo(), request.tradeNumber(), payTime)) {
            log.warn("支付单状态已被并发修改，忽略本次回调 outOrderNo={}", payBill.getOutOrderNo());
            return;
        }
        PayBill paidBill = payBillRepository.findByOutOrderNo(payBill.getOutOrderNo());
        notifyOrderPaid(paidBill == null ? payBill : paidBill, request.tradeNumber(), payTime);
    }

    private void notifyOrderPaid(PayBill payBill, String tradeNumber, LocalDateTime payTime) {
        Result<Void> result;
        try {
            result = orderClient.markPaid(payBill.getOrderNumber(),
                    new OrderPaidCommand(payBill.getOrderNumber(), tradeNumber, payBill.getAmount(), payTime));
        } catch (RuntimeException e) {
            // 抛出让回调失败以便重试；支付单已是已支付，重试会走上面的幂等通知分支
            log.error("通知订单服务支付成功失败 orderNumber={}", payBill.getOrderNumber(), e);
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "通知订单服务失败，请稍后重试支付回调");
        }
        if (result == null) {
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "订单服务无响应，请稍后重试支付回调");
        }
        if (result.isSuccess()) {
            return;
        }
        if (result.code() == ResultCode.ORDER_STATUS_INVALID.getCode()) {
            log.warn("订单已取消但收到支付，触发自动退款 orderNumber={}", payBill.getOrderNumber());
            try {
                refundApplicationService.refund(
                        new com.ticket.api.pay.dto.RefundCommand(
                                payBill.getOrderNumber(), payBill.getAmount(), "订单已取消，自动退款"));
            } catch (RuntimeException e) {
                log.error("订单已取消，自动退款失败，需要人工处理 orderNumber={}", payBill.getOrderNumber(), e);
                throw new BusinessException(ResultCode.REFUND_FAILED, "订单已取消，自动退款失败，请联系客服");
            }
            return;
        }
        throw new BusinessException(result.code(), result.message());
    }
}
