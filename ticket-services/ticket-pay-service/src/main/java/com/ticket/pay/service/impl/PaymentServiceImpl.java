package com.ticket.pay.service.impl;

import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.pay.dto.ChangePayCreateCommand;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.channel.PayCreateResult;
import com.ticket.pay.channel.PaymentChannel;
import com.ticket.pay.dto.PaymentCreation;
import com.ticket.pay.entity.PayBill;
import com.ticket.pay.repository.PayBillRepository;
import com.ticket.pay.service.PaymentService;
import com.ticket.pay.support.PaymentChannelRegistry;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 支付单应用服务。
 * outOrderNo 由订单号确定性生成（P + orderNumber），配合唯一索引实现“同一订单只有一张支付单”，
 * 因此重复发起支付是幂等的，不需要额外幂等表。
 */
@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentServiceImpl.class);
    private static final String OUT_ORDER_NO_PREFIX = "P";

    private final PayBillRepository payBillRepository;
    private final PaymentChannelRegistry channelRegistry;
    private final OrderClient orderClient;

    /** 对外接口：用户为自己的待支付订单创建支付，返回收银台地址 */
    @Override
    public PaymentCreation createForUser(String orderNumber, String channelCode) {
        Long userId = UserContext.requireUserId();
        OrderDTO order = Optional.ofNullable(RemoteResults.requireSuccess(orderClient.getOrder(orderNumber))).
                orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND, "订单不存在"));
        if (!userId.equals(order.userId())) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权支付他人的订单");
        }
        if (!OrderStatus.canStartPayment(order.status(), order.expireAt(), LocalDateTime.now())) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "只有未过期的待支付订单可以发起支付");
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

    @Override
    public String payUrl(PayBill bill) {
        if (bill == null || bill.getStatus() != PayStatus.NO_PAY) {
            return "";
        }
        return channelRegistry.resolve(bill.getChannel()).create(bill).payUrl();
    }

    private PayBill createPayment(String orderNumber, Long userId, BigDecimal amount, String channelCode) {
        String outOrderNo = OUT_ORDER_NO_PREFIX + orderNumber;
        Optional<PayBill> existing = payBillRepository.findByOutOrderNo(outOrderNo);
        if (existing.isPresent()) {
            return reusePayment(existing.get(), userId, amount);
        }
        PaymentChannel channel = channelRegistry.resolve(channelCode);
        PayBill payBill = new PayBill();
        payBill.setOutOrderNo(outOrderNo);
        payBill.setOrderNumber(orderNumber);
        payBill.setBizType(PayBill.BIZ_ORDER);
        payBill.setBizNo(orderNumber);
        payBill.setUserId(userId);
        payBill.setAmount(amount);
        payBill.setChannel(channel.code());
        payBill.setStatus(PayStatus.NO_PAY);
        try {
            payBillRepository.save(payBill);
        } catch (DuplicateKeyException e) {
            // 并发创建同一订单的支付单，返回先落库的那张
            PayBill saved = payBillRepository.findByOutOrderNo(outOrderNo).orElseThrow(() -> e);
            return reusePayment(saved, userId, amount);
        }
        log.info("支付单已创建 outOrderNo={} orderNumber={} amount={} channel={}",
                outOrderNo, orderNumber, amount, channel.code());
        return payBill;
    }

    @Override
    public PayBill createChangePayment(ChangePayCreateCommand command) {
        String orderNumber = command.orderNumber();
        String gene = orderNumber.length() <= 4 ? orderNumber
                : orderNumber.substring(orderNumber.length() - 4);
        String outOrderNo = "PC" + command.changeNo() + "-" + gene;
        if (outOrderNo.length() > 64) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "改签支付单号长度不能超过 64");
        }
        Optional<PayBill> existing = payBillRepository.findByOutOrderNo(outOrderNo);
        if (existing.isPresent()) {
            return reuseChangePayment(existing.get(), command);
        }
        String requestedChannel = command.channel();
        if (requestedChannel == null || requestedChannel.isBlank()) {
            requestedChannel = payBillRepository.findByOrderNumber(orderNumber).
                    map(PayBill::getChannel).
                    orElse(null);
        }
        PaymentChannel channel = channelRegistry.resolve(requestedChannel);
        PayBill payBill = new PayBill();
        payBill.setOutOrderNo(outOrderNo);
        payBill.setOrderNumber(orderNumber);
        payBill.setBizType(PayBill.BIZ_CHANGE_DIFF);
        payBill.setBizNo(command.changeNo());
        payBill.setUserId(command.userId());
        payBill.setAmount(command.amount());
        payBill.setChannel(channel.code());
        payBill.setStatus(PayStatus.NO_PAY);
        try {
            payBillRepository.save(payBill);
        } catch (DuplicateKeyException e) {
            PayBill saved = payBillRepository.findByOutOrderNo(outOrderNo).orElseThrow(() -> e);
            return reuseChangePayment(saved, command);
        }
        log.info("改签差价支付单已创建 outOrderNo={} orderNumber={} changeNo={} amount={} channel={}",
                outOrderNo, orderNumber, command.changeNo(), command.amount(), channel.code());
        return payBill;
    }

    private PayBill reuseChangePayment(PayBill bill, ChangePayCreateCommand command) {
        if (!bill.getUserId().equals(command.userId())
                || bill.getAmount() == null || bill.getAmount().compareTo(command.amount()) != 0
                || !bill.getOrderNumber().equals(command.orderNumber())
                || !PayBill.BIZ_CHANGE_DIFF.equals(bill.getBizType())
                || !command.changeNo().equals(bill.getBizNo())) {
            throw new BusinessException(ResultCode.CONFLICT, "同一改签支付单不能更换订单、用户或金额");
        }
        if (command.channel() != null && !command.channel().isBlank()
                && !command.channel().equalsIgnoreCase(bill.getChannel())) {
            throw new BusinessException(ResultCode.CONFLICT, "同一改签支付单不能更换支付渠道");
        }
        return bill;
    }

    private PayBill reusePayment(PayBill bill, Long userId, BigDecimal amount) {
        if (!bill.getUserId().equals(userId) || bill.getAmount().compareTo(amount) != 0) {
            throw new BusinessException(ResultCode.CONFLICT, "同一订单不能更换支付用户或金额");
        }
        if (bill.getStatus() != PayStatus.NO_PAY) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "支付单已完成，无法再次发起支付");
        }
        return bill;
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

    @Override
    public Optional<PayBill> findByOutOrderNo(String outOrderNo) {
        if (outOrderNo == null || outOrderNo.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "支付单号不能为空");
        }
        return payBillRepository.findByOutOrderNo(outOrderNo);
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
