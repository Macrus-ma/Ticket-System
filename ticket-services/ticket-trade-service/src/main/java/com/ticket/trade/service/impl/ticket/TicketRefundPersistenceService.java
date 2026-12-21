package com.ticket.trade.service.impl.ticket;

import com.ticket.api.order.dto.OrderRefundLedgerCommand;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.repository.ticket.TicketRefundRepository;
import com.ticket.trade.repository.ticket.TicketRepository;
import com.ticket.trade.service.impl.notification.NotificationOutboxService;
import com.ticket.trade.service.order.OrderRefundService;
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

    private final TicketRepository ticketRepository;
    private final TicketRefundRepository ticketRefundRepository;
    private final OrderRefundService orderRefundService;
    private final NotificationOutboxService notificationOutboxService;

    @Transactional(rollbackFor = Exception.class)
    public void freezeAndCreate(Ticket ticket, TicketRefund refund) {
        if (!ticketRepository.freezeForRefund(ticket.getId())) {
            throw new BusinessException(ResultCode.TICKET_STATUS_INVALID, "电子票状态已变化，无法发起退票");
        }
        ticketRefundRepository.save(refund);
    }

    @Transactional(rollbackFor = Exception.class)
    public void complete(TicketRefund refund, Ticket ticket, OrderRefundLedgerCommand command,
                         LocalDateTime now) {
        orderRefundService.applyTicketRefund(command);
        if (!ticketRepository.markRefunded(ticket.getId(), now)) {
            throw new IllegalStateException("电子票标记已退款失败 ticketCode=" + ticket.getTicketCode());
        }
        if (ticketRefundRepository.markSuccess(refund.getId(), now) == 0) {
            throw new IllegalStateException("退款单状态更新失败 refundNo=" + refund.getRefundNo());
        }
        notificationOutboxService.appendTicketRefunded(refund, ticket, now);
    }
}
