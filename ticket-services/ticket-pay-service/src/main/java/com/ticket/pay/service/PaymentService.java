package com.ticket.pay.service;

import com.ticket.api.pay.dto.ChangePayCreateCommand;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.pay.dto.PaymentCreation;
import com.ticket.pay.entity.PayBill;

import java.util.Optional;

public interface PaymentService {

    PaymentCreation createForUser(String orderNumber, String channelCode);

    PayBill createPayment(PayCreateCommand command);

    /** 为改签差价创建（或复用）独立支付单；不改变原订单支付单与 PAID 通知语义 */
    PayBill createChangePayment(ChangePayCreateCommand command);

    /** 为待支付且未过期的支付单现取渠道收银台地址；已支付/已关闭返回空串。 */
    String payUrl(PayBill bill);

    PayBill getByOrderNumber(String orderNumber);

    Optional<PayBill> findByOrderNumber(String orderNumber);

    Optional<PayBill> findByOutOrderNo(String outOrderNo);

    PayBill getOwnedByOrderNumber(String orderNumber);
}
