package com.ticket.order.application.reconcile;

/**
 * 单条发现项的对外视图（管理端展示用）。
 * <p>
 * 与落库模型分开：级别保持枚举名字符串，前端和运维脚本读到的是稳定值，不依赖枚举的本地化文案。
 * </p>
 */
public record ReconcileFindingView(
        String orderNumber,
        String type,
        String severity,
        String detail
) {
}
