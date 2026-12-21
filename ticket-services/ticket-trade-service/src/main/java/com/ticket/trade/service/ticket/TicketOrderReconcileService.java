package com.ticket.trade.service.ticket;

import com.ticket.trade.dto.ticket.TicketReconcileResult;

import java.time.LocalDateTime;

public interface TicketOrderReconcileService {

    void issuePending();

    TicketReconcileResult reconcileRecent();

    TicketReconcileResult backfill(LocalDateTime fromPayTime);
}
