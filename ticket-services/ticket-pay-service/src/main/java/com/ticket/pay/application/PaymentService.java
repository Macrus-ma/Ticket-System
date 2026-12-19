package com.ticket.pay.application;

import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.pay.domain.model.PayBill;

import java.util.Optional;

public interface PaymentService {

    PaymentCreation createForUser(String orderNumber, String channelCode);

    PayBill createPayment(PayCreateCommand command);

    /** 为待支付且未过期的支付单现取渠道收银台地址；已支付/已关闭返回空串。 */
    String payUrl(PayBill bill);

    PayBill getByOrderNumber(String orderNumber);

    Optional<PayBill> findByOrderNumber(String orderNumber);

    PayBill getOwnedByOrderNumber(String orderNumber);
}
