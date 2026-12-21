package com.ticket.trade.service.order;

import com.ticket.api.order.dto.OrderRefundLedgerCommand;
import com.ticket.trade.dto.order.OrderChangeLedgerCommand;
import com.ticket.trade.entity.order.Order;

public interface OrderRefundService {

    Order applyTicketRefund(OrderRefundLedgerCommand command);

    Order applyChangeSupplement(OrderChangeLedgerCommand command);

    Order applyChangeRefund(OrderChangeLedgerCommand command);
}
