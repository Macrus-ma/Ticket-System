package com.ticket.pay.application;

import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.pay.domain.model.RefundBill;

import java.util.Optional;

public interface RefundService {

    RefundBill refund(RefundCommand command);

    RefundBill refundOwned(RefundCommand command);

    Optional<RefundBill> findByOrderNumber(String orderNumber);

    Optional<RefundBill> findByRefundRequestNo(String refundRequestNo);
}
