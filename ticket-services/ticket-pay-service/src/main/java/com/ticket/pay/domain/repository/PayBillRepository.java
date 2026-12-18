package com.ticket.pay.domain.repository;

import com.ticket.pay.domain.model.PayBill;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 支付单仓储。状态更新全部是 CAS，重复回调不会重复改状态。
 * 单条查询用 {@link Optional} 表达“查不到”，不用 null 当错误。
 */
public interface PayBillRepository {

    void save(PayBill bill);

    Optional<PayBill> findByOutOrderNo(String outOrderNo);

    Optional<PayBill> findByOrderNumber(String orderNumber);

    /** 在当前事务内对支付单加行锁后查询（退款创建串行化使用） */
    Optional<PayBill> lockByOutOrderNo(String outOrderNo);

    /** CAS 待支付 → 已支付 */
    boolean markPaid(String outOrderNo, String tradeNumber, LocalDateTime payTime);

    /** CAS 已支付 → 已退款 */
    boolean markRefunded(String outOrderNo);
}
