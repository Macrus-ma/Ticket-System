package com.ticket.trade.dto.ticket;

/**
 * 票务补票/出票超时补偿一次巡检或手动补票的统计结果。
 */
public record TicketReconcileResult(
        int scanned,
        int issued,
        int refundRequested,
        int skipped,
        int failed
) {
}
