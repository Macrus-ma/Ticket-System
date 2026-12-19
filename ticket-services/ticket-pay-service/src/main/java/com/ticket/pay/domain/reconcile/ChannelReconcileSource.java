package com.ticket.pay.domain.reconcile;

/** 对账数据来源：BILL 日账单；BILL_FALLBACK 日账单不可用后逐笔查询；QUERY_ONLY 渠道本身无账单能力。 */
public enum ChannelReconcileSource {
    BILL,
    BILL_FALLBACK,
    QUERY_ONLY
}
