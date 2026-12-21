package com.ticket.trade.rule.reconcile.order;

import com.ticket.trade.enums.order.ReconcileFindingType;
import com.ticket.trade.enums.order.ReconcileSeverity;

/**
 * 一条对账发现项。
 * <p>
 * 只携带「类型 + 级别 + 中文说明」：订单号由扫描上下文补充，
 * 这样分类器是纯函数，单测只需要构造快照，不需要数据库或订单模型。
 * </p>
 */
public record ReconcileFinding(
        ReconcileFindingType type,
        ReconcileSeverity severity,
        String detail
) {

    /** 无法判定时的统一构造入口，避免各处漏写 WARN 级别 */
    public static ReconcileFinding unknown(String detail) {
        return new ReconcileFinding(ReconcileFindingType.UNKNOWN, ReconcileSeverity.WARN, detail);
    }
}
