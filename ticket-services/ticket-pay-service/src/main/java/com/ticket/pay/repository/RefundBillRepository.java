package com.ticket.pay.repository;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.pay.entity.RefundBill;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 退款单仓储。单条查询用 {@link Optional} 表达“查不到”，不用 null 当错误。
 */
public interface RefundBillRepository extends IService<RefundBill> {

    /** 按退款业务号点查（支付渠道与票务退款请求号的幂等主键） */
    Optional<RefundBill> findByOutOrderNo(String outOrderNo);

    /** 按订单号查最早的一张退款单，仅保留给旧对账接口兼容；新逻辑请使用列表或请求号查询 */
    Optional<RefundBill> findByOrderNumber(String orderNumber);

    List<RefundBill> listByOrderNumber(String orderNumber);

    /**
     * 渠道对账按创建时间窗口扫描退款单；跨分片广播查询，调用方按本地支付单渠道过滤。
     */
    List<RefundBill> findByCreatedBetween(LocalDateTime from, LocalDateTime to, int limit);

    BigDecimal sumActiveAmountByOrderNumber(String orderNumber);

    /** 处理中 → 成功，按退款业务号定位 */
    boolean markSuccess(String outOrderNo, LocalDateTime refundTime);

    /** 处理中 → 失败，按退款业务号定位 */
    boolean markFailed(String outOrderNo, String reason);
}
