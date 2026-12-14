package com.ticket.pay.service;

import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.pay.application.PaymentCreation;
import com.ticket.pay.domain.model.PayBill;

import java.util.Optional;

public interface PaymentService {

    PaymentCreation createForUser(String orderNumber, String channelCode);

    PayBill createPayment(PayCreateCommand command);

    PayBill getByOrderNumber(String orderNumber);

    Optional<PayBill> findByOrderNumber(String orderNumber);

    PayBill getOwnedByOrderNumber(String orderNumber);
}
