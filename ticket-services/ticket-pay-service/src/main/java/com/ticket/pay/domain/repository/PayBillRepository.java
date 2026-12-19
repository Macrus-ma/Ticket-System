package com.ticket.pay.domain.repository;

import com.ticket.pay.domain.model.PayBill;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 支付单仓储。状态更新全部是 CAS，重复回调不会重复改状态。
 * 单条查询用 {@link Optional} 表达“查不到”，不用 null 当错误。
 */
public interface PayBillRepository {

    void save(PayBill bill);

    Optional<PayBill> findByOutOrderNo(String outOrderNo);

    /** 按订单号查询原订单支付单（不含改签差价支付单） */
    Optional<PayBill> findByOrderNumber(String orderNumber);

    /** 查询订单下所有已支付支付单（原订单 + 改签补款），用于聚合可退余额与拆分退款 */
    List<PayBill> findPaidByOrderNumber(String orderNumber);

    Optional<PayBill> findById(Long id);

    /**
     * 渠道对账按创建时间窗口扫描支付单；跨分片广播查询，调用方用 limit 限制单次扫描量。
     */
    List<PayBill> findByChannelCreatedBetween(String channel, LocalDateTime from, LocalDateTime to, int limit);

    /** 在当前事务内对支付单加行锁后查询（退款创建串行化使用） */
    Optional<PayBill> lockByOutOrderNo(String outOrderNo);

    /** CAS 待支付 → 已支付 */
    boolean markPaid(String outOrderNo, String tradeNumber, LocalDateTime payTime);

    /** CAS 已支付 → 已退款 */
    boolean markRefunded(String outOrderNo);

    /**
     * 支付宝查单补偿候选：NO_PAY 且渠道 ALIPAY、创建时间在窗口内、next_query_time 到期或为空。
     * 按创建时间升序保证积压时先处理更早的支付单。
     */
    List<PayBill> findAlipayQueryCandidates(LocalDateTime now, LocalDateTime createdAfter,
                                            LocalDateTime createdBefore, int limit);

    /** CAS 认领一条待查询支付单：只允许 next_query_time 到期/为空时更新租约，避免多实例重复查单。 */
    boolean claimQuery(String outOrderNo, LocalDateTime now, LocalDateTime leaseUntil);

    /** 查询完成后写入下一次查询时间（退避或停止）。 */
    void scheduleNextQuery(String outOrderNo, LocalDateTime nextQueryTime);
}
