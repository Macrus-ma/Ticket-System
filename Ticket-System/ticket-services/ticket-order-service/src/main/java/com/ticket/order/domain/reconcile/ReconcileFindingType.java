package com.ticket.order.domain.reconcile;

/**
 * 对账发现项类型。
 * <p>
 * 类型是给人和告警系统看的最小语义单元：同一类型可以跨订单聚合，
 * 也能直接落库按类型统计（「今天缺扣减的订单有多少」）。
 * </p>
 */
public enum ReconcileFindingType {

    /** 待支付/已支付/已退款订单缺少扣减库存流水：可能已经卖出票但库存没扣，超卖风险 */
    MISSING_DEDUCT,

    /** 已取消/已退款订单缺少释放库存流水：票没退回去，库存被长期占用（少卖） */
    MISSING_RELEASE,

    /** 已支付/已退款订单查不到支付单：订单与支付两侧账目对不上 */
    PAY_BILL_MISSING,

    /** 订单状态与支付单状态不一致（例如订单已支付但支付单仍待支付、订单已取消但支付单已支付） */
    PAY_STATUS_MISMATCH,

    /** 订单金额与支付单金额不一致 */
    AMOUNT_MISMATCH,

    /** 依赖服务不可用或数据缺失，无法给出确定结论；不能当成「没问题」，也不能直接判异常 */
    ORPHAN_DEDUCT,

    UNKNOWN
}
