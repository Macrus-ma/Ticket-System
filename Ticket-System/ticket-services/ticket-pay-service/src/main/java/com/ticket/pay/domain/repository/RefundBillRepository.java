package com.ticket.pay.domain.repository;

import com.ticket.pay.domain.model.RefundBill;

import java.time.LocalDateTime;

/**
 * 退款单仓储。
 */
public interface RefundBillRepository {

    void save(RefundBill refundBill);

    RefundBill findByOrderNumber(String orderNumber);

    /** 处理中 → 成功 */
    boolean markSuccess(String orderNumber, LocalDateTime refundTime);

    /** 处理中 → 失败 */
    boolean markFailed(String orderNumber, String reason);
}
