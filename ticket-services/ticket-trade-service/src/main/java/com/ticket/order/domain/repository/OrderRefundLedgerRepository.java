package com.ticket.order.domain.repository;

import com.ticket.order.domain.model.OrderRefundLedger;

import java.util.Optional;

public interface OrderRefundLedgerRepository {

    Optional<OrderRefundLedger> findByTicketRefundNo(String ticketRefundNo);

    void insert(OrderRefundLedger ledger);
}
