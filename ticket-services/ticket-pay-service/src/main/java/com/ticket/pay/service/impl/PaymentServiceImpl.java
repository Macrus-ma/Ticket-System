package com.ticket.pay.service.impl;

import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.application.PaymentCreation;
import com.ticket.pay.application.support.PaymentChannelRegistry;
import com.ticket.pay.domain.channel.PayCreateResult;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.service.PaymentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * 支付单应用服务。
 * outOrderNo 由订单号确定性生成（P + orderNumber），配合唯一索引实现“同一订单只有一张支付单”，
 * 因此重复发起支付是幂等的，不需要额外幂等表。
 */
@Service
public class PaymentServiceImpl implements PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentServiceImpl.class);
    private static final String OUT_ORDER_NO_PREFIX = "P";

    private final PayBillRepository payBillRepository;
    private final PaymentChannelRegistry channelRegistry;
    private final OrderClient orderClient;

    public PaymentServiceImpl(PayBillRepository payBillRepository,
                                     PaymentChannelRegistry channelRegistry,
                                     OrderClient orderClient) {
        this.payBillRepository = payBillRepository;
        this.channelRegistry = channelRegistry;
        this.orderClient = orderClient;
    }

    /** 对外接口：用户为自己的待支付订单创建支付，返回收银台地址 */
    @Override
    public PaymentCreation createForUser(String orderNumber, String channelCode) {
        Long userId = UserContext.requireUserId();
        OrderDTO order = Optional.ofNullable(RemoteResults.requireSuccess(orderClient.getOrder(orderNumber))).
                orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND, "订单不存在"));
        if (!userId.equals(order.userId())) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权支付他人的订单");
        }
        // 用 equals 比较可空状态，避免拆箱 NPE，也不用手写判空分支
        if (!Integer.valueOf(OrderStatus.NO_PAY.getCode()).equals(order.status())) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "只有待支付订单可以发起支付");
        }
        PayBill payBill = createPayment(orderNumber, userId, order.totalAmount(), channelCode);
        PaymentChannel channel = channelRegistry.resolve(payBill.getChannel());
        PayCreateResult result = channel.create(payBill);
        return new PaymentCreation(payBill, result.payUrl());
    }

    /** 内部接口：订单服务按 orderNumber 创建支付单，幂等；字段级约束已由入口 @Valid 校验 */
    @Override
    public PayBill createPayment(PayCreateCommand command) {
        return createPayment(command.orderNumber(), command.userId(), command.amount(), null);
    }

    /** 参数已由两个入口（对外 Controller / 内部 Controller）的 @Valid 保证，不再重复判空 */
    @Override
    public PayBill createPayment(String orderNumber, Long userId, BigDecimal amount, String channelCode) {
        String outOrderNo = OUT_ORDER_NO_PREFIX + orderNumber;
        Optional<PayBill> existing = payBillRepository.findByOutOrderNo(outOrderNo);
        if (existing.isPresent()) {
            return existing.get();
        }
        PaymentChannel channel = channelRegistry.resolve(channelCode);
        PayBill payBill = new PayBill();
        payBill.setOutOrderNo(outOrderNo);
        payBill.setOrderNumber(orderNumber);
        payBill.setUserId(userId);
        payBill.setAmount(amount);
        payBill.setChannel(channel.code());
        payBill.setStatus(PayStatus.NO_PAY);
        try {
            payBillRepository.save(payBill);
        } catch (DuplicateKeyException e) {
            // 并发创建同一订单的支付单，返回先落库的那张
            return payBillRepository.findByOutOrderNo(outOrderNo).orElseThrow(() -> e);
        }
        log.info("支付单已创建 outOrderNo={} orderNumber={} amount={} channel={}",
                outOrderNo, orderNumber, amount, channel.code());
        return payBill;
    }

    @Override
    public PayBill getByOrderNumber(String orderNumber) {
        return payBillRepository.findByOrderNumber(orderNumber).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "支付单不存在"));
    }

    /**
     * 对账用查询：支付单可能尚未创建（用户还没发起支付），返回空由调用方区分
     * “没有支付单”和“查询失败”，不能抛异常把两者混在一起。
     */
    @Override
    public Optional<PayBill> findByOrderNumber(String orderNumber) {
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "订单号不能为空");
        }
        return payBillRepository.findByOrderNumber(orderNumber);
    }

    /** 用户只能查询自己的支付单 */
    @Override
    public PayBill getOwnedByOrderNumber(String orderNumber) {
        Long userId = UserContext.requireUserId();
        PayBill payBill = getByOrderNumber(orderNumber);
        if (!userId.equals(payBill.getUserId())) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的支付单");
        }
        return payBill;
    }
}
