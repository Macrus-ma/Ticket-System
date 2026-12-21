package com.ticket.pay.service.impl;

import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.channel.PayCallbackRequest;
import com.ticket.pay.channel.PaymentChannel;
import com.ticket.pay.dto.MockCallbackCommand;
import com.ticket.pay.entity.PayBill;
import com.ticket.pay.repository.PayBillRepository;
import com.ticket.pay.service.PaymentCallbackService;
import com.ticket.pay.support.PaymentChannelRegistry;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class PaymentCallbackServiceImpl implements PaymentCallbackService {

    private static final Logger log = LoggerFactory.getLogger(PaymentCallbackServiceImpl.class);

    private static final DateTimeFormatter ALIPAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PayBillRepository payBillRepository;
    private final PaymentChannelRegistry paymentChannelRegistry;
    private final RefundPersistenceService refundPersistenceService;
    private final PayOrderNotificationService payOrderNotificationService;

    @Override
    public void handleMockCallback(MockCallbackCommand request) {
        PayBill payment = payBillRepository.findByOutOrderNo(request.outOrderNo()).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "支付单不存在"));
        if (!"MOCK".equals(payment.getChannel())) {
            throw new BusinessException(ResultCode.PAY_FAILED, "支付单与回调渠道不匹配");
        }
        PaymentChannel channel = paymentChannelRegistry.resolve(payment.getChannel());
        if (!channel.verifyCallback(new PayCallbackRequest(request.outOrderNo(), request.tradeNumber(),
                request.amount(), payment.getChannel()))) {
            throw new BusinessException(ResultCode.PAY_FAILED, "支付回调校验失败：金额与支付单不一致");
        }
        if (payment.getStatus() == PayStatus.NO_PAY) {
            refundPersistenceService.confirmPayment(payment, request.tradeNumber(), LocalDateTime.now());
        }
        if (payment.isOrderBill()) {
            payOrderNotificationService.deliver(payment.getOrderNumber(), PayOrderNotificationService.PAID);
        }
    }

    @Override
    public void handleChannelCallback(String channelCode, Map<String, String> rawParams) {
        String channel = channelCode == null ? "" : channelCode.trim().toUpperCase(Locale.ROOT);
        if (!"ALIPAY".equals(channel)) {
            throw new BusinessException(ResultCode.PAY_FAILED, "不支持的支付回调渠道");
        }
        if (rawParams == null) {
            throw new BusinessException(ResultCode.PAY_FAILED, "支付回调参数为空");
        }
        String outOrderNo = rawParams.get("out_trade_no");
        String tradeNumber = rawParams.get("trade_no");
        if (outOrderNo == null || outOrderNo.isBlank() || tradeNumber == null || tradeNumber.isBlank()) {
            throw new BusinessException(ResultCode.PAY_FAILED, "支付回调缺少支付单号或渠道交易号");
        }
        BigDecimal amount;
        try {
            amount = new BigDecimal(rawParams.getOrDefault("total_amount", ""));
        } catch (NumberFormatException e) {
            throw new BusinessException(ResultCode.PAY_FAILED, "支付回调金额格式错误");
        }
        PayBill payment = payBillRepository.findByOutOrderNo(outOrderNo).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "支付单不存在"));
        if (!channel.equals(payment.getChannel())) {
            throw new BusinessException(ResultCode.PAY_FAILED, "支付单与回调渠道不匹配");
        }
        PaymentChannel callbackChannel = paymentChannelRegistry.resolve(channel);
        PayCallbackRequest callback = new PayCallbackRequest(outOrderNo, tradeNumber, amount, channel, rawParams);
        if (!callbackChannel.verifyCallback(callback)) {
            throw new BusinessException(ResultCode.PAY_FAILED, "支付回调验签或金额校验失败");
        }
        String tradeStatus = rawParams.get("trade_status");
        if (!"TRADE_SUCCESS".equals(tradeStatus) && !"TRADE_FINISHED".equals(tradeStatus)) {
            // 已验签、已核对商户/订单/金额的非成功状态通知：确认收到但不改支付状态，避免支付宝无限重试
            log.info("收到非成功的支付宝支付通知，保持支付单状态 outOrderNo={} tradeStatus={}", outOrderNo, tradeStatus);
            return;
        }
        if (payment.getStatus() == PayStatus.NO_PAY) {
            refundPersistenceService.confirmPayment(payment, tradeNumber, parseTime(rawParams.get("gmt_payment")));
        }
        // 重复通知/查单补偿都可能走到这里：通知任务按 (orderNumber, PAID) 幂等认领
        if (payment.isOrderBill()) {
            payOrderNotificationService.deliver(payment.getOrderNumber(), PayOrderNotificationService.PAID);
        }
    }

    private LocalDateTime parseTime(String text) {
        if (text == null || text.isBlank()) {
            return LocalDateTime.now();
        }
        try {
            return LocalDateTime.parse(text.trim(), ALIPAY_TIME);
        } catch (DateTimeParseException e) {
            return LocalDateTime.now();
        }
    }
}
