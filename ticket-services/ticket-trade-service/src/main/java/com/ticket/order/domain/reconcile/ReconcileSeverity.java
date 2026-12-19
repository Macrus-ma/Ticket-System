package com.ticket.order.domain.reconcile;

/**
 * 对账发现项级别。
 * <p>
 * ERROR：订单/库存/资金已经不一致，需要人工核对甚至赔付，必须告警；
 * WARN：存在状态偏差或证据不足，可能自愈（回调重试）也可能需要人工，先观察；
 * INFO：仅提示，不影响资金与库存。当前分类器不产生 INFO，保留给后续扩展（如“扫描覆盖不完整”）。
 * </p>
 */
public enum ReconcileSeverity {

    ERROR,

    WARN,

    INFO
}
