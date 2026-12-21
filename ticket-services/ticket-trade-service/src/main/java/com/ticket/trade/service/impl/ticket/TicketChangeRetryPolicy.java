package com.ticket.trade.service.impl.ticket;

import com.ticket.trade.entity.ticket.TicketChange;

/** 改签、补款和退款共用同一重试计数口径及退避上限。 */
final class TicketChangeRetryPolicy {

    private TicketChangeRetryPolicy() {
    }

    static int current(TicketChange change) {
        return change.getRetryCount() == null ? 0 : change.getRetryCount();
    }

    static int next(TicketChange change) {
        return current(change) + 1;
    }

    static long backoffSeconds(int retries) {
        return Math.min(300L, 5L * Math.max(1, Math.min(retries, 60)));
    }
}
