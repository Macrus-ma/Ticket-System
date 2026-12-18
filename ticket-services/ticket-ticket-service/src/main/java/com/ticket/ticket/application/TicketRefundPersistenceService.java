package com.ticket.ticket.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.model.TicketRefund;
import com.ticket.ticket.domain.repository.TicketRefundRepository;
import com.ticket.ticket.domain.repository.TicketRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 发起按票退票的本地事务：冻结票（可入场→退款中）与写退款申请同成同败，
 * 防止同一张票并发发起两笔退票或冻结后没有可重试的退款任务。
 */
@Service
public class TicketRefundPersistenceService {

    private final TicketRepository tickets;
    private final TicketRefundRepository refunds;

    public TicketRefundPersistenceService(TicketRepository tickets, TicketRefundRepository refunds) {
        this.tickets = tickets;
        this.refunds = refunds;
    }

    @Transactional(rollbackFor = Exception.class)
    public void freezeAndCreate(Ticket ticket, TicketRefund refund) {
        if (!tickets.freezeForRefund(ticket.id())) {
            throw new BusinessException(ResultCode.TICKET_STATUS_INVALID, "电子票状态已变化，无法发起退票");
        }
        refunds.insert(refund);
    }
}
