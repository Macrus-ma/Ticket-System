package com.ticket.pay.domain.repository;

import com.ticket.pay.domain.model.RefundBill;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 退款单仓储。单条查询用 {@link Optional} 表达“查不到”，不用 null 当错误。
 */
public interface RefundBillRepository {

    void save(RefundBill refundBill);

    Optional<RefundBill> findByOrderNumber(String orderNumber);

    /** 处理中 → 成功 */
    boolean markSuccess(String orderNumber, LocalDateTime refundTime);

    /** 处理中 → 失败 */
    boolean markFailed(String orderNumber, String reason);
}
