package com.ticket.ticket.application;

import com.ticket.api.order.dto.OrderRefundLedgerCommand;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.order.application.OrderRefundService;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.model.TicketRefund;
import com.ticket.ticket.domain.repository.TicketRefundRepository;
import com.ticket.ticket.domain.repository.TicketRepository;
import com.ticket.trade.notification.application.NotificationOutboxService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 发起按票退票的本地事务：冻结票（可入场→退款中）与写退款申请同成同败，
 * 防止同一张票并发发起两笔退票或冻结后没有可重试的退款任务；
 * 支付确认后的订单台账、票/退款状态与通知事件也在同一个本地事务里提交。
 */
@Service
@RequiredArgsConstructor
public class TicketRefundPersistenceService {

    private final TicketRepository tickets;
    private final TicketRefundRepository refunds;
    private final OrderRefundService orderRefundService;
    private final NotificationOutboxService notificationOutbox;

    @Transactional(rollbackFor = Exception.class)
    public void freezeAndCreate(Ticket ticket, TicketRefund refund) {
        if (!tickets.freezeForRefund(ticket.id())) {
            throw new BusinessException(ResultCode.TICKET_STATUS_INVALID, "电子票状态已变化，无法发起退票");
        }
        refunds.insert(refund);
    }

    @Transactional(rollbackFor = Exception.class)
    public void complete(TicketRefund refund, Ticket ticket, OrderRefundLedgerCommand command,
                         LocalDateTime now) {
        orderRefundService.applyTicketRefund(command);
        if (!tickets.markRefunded(ticket.id(), now)) {
            throw new IllegalStateException("电子票标记已退款失败 ticketCode=" + ticket.ticketCode());
        }
        if (refunds.markSuccess(refund.id(), now) == 0) {
            throw new IllegalStateException("退款单状态更新失败 refundNo=" + refund.refundNo());
        }
        notificationOutbox.appendTicketRefunded(refund, ticket, now);
    }
}
