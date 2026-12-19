package com.ticket.pay.domain.reconcile;

/**
 * 渠道对账差异类型。只报告不自动改数；方向相关的差异拆成明确类型，便于人工按类型处理。
 */
public enum ChannelReconcileFindingType {
    CHANNEL_PAID_LOCAL_NOT_PAID("渠道已支付但本地未成功", ChannelReconcileSeverity.ERROR),
    LOCAL_PAID_CHANNEL_NOT_FOUND("本地已支付但渠道无单", ChannelReconcileSeverity.ERROR),
    PAY_AMOUNT_MISMATCH("支付金额不一致", ChannelReconcileSeverity.ERROR),
    PAY_STATUS_MISMATCH("支付状态不一致", ChannelReconcileSeverity.WARN),
    CHANNEL_ONLY_PAYMENT("渠道有支付本地无单", ChannelReconcileSeverity.ERROR),
    LOCAL_REFUND_SUCCESS_CHANNEL_NOT_SUCCESS("本地退款成功但渠道未成功", ChannelReconcileSeverity.ERROR),
    CHANNEL_REFUND_SUCCESS_LOCAL_NOT_SUCCESS("渠道退款成功但本地未成功", ChannelReconcileSeverity.ERROR),
    REFUND_AMOUNT_MISMATCH("退款金额不一致", ChannelReconcileSeverity.ERROR),
    CHANNEL_ONLY_REFUND("渠道有退款本地无单", ChannelReconcileSeverity.ERROR),
    UNKNOWN("渠道查询或账单解析异常，无法判断", ChannelReconcileSeverity.WARN);

    private final String label;
    private final ChannelReconcileSeverity severity;

    ChannelReconcileFindingType(String label, ChannelReconcileSeverity severity) {
        this.label = label;
        this.severity = severity;
    }

    public String label() {
        return label;
    }

    public ChannelReconcileSeverity severity() {
        return severity;
    }
}
