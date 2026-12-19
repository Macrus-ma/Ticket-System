package com.ticket.ticket.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.order.application.OrderChangeLedgerCommand;
import com.ticket.order.application.OrderRefundService;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.model.TicketChange;
import com.ticket.ticket.domain.repository.TicketChangeRepository;
import com.ticket.ticket.domain.repository.TicketRepository;
import com.ticket.trade.notification.application.NotificationOutboxService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 改签本地事务边界：冻结票与写改签申请同成同败；完成时票面更新、改签单成功、
 * 订单补款台账与通知事件同成同败；撤销待补款时恢复票面与改签失败同成同败。
 */
@Service
@RequiredArgsConstructor
public class TicketChangePersistenceService {

    private final TicketRepository tickets;
    private final TicketChangeRepository changes;
    private final NotificationOutboxService notificationOutbox;
    private final OrderRefundService orderRefundService;

    @Transactional(rollbackFor = Exception.class)
    public void create(Ticket ticket, TicketChange change) {
        if (!tickets.beginChange(ticket.id())) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED,
                    "电子票当前状态不支持改签，或已改签过一次");
        }
        changes.insert(change);
    }

    @Transactional(rollbackFor = Exception.class)
    public void complete(TicketChange change, Ticket changedTicket, LocalDateTime now, BigDecimal supplementAmount) {
        if (!tickets.completeChange(changedTicket)) {
            throw new IllegalStateException("电子票改签落库失败 ticketCode=" + change.ticketCode());
        }
        if (changes.markSuccess(change.id(), now) == 0) {
            throw new IllegalStateException("改签单状态更新失败 changeNo=" + change.changeNo());
        }
        if (supplementAmount != null && supplementAmount.signum() > 0) {
            orderRefundService.applyChangeSupplement(new OrderChangeLedgerCommand(change.orderNumber(),
                    change.changeNo(), change.ticketId(), change.ticketCode(), supplementAmount, now));
        }
        notificationOutbox.appendTicketChanged(change, changedTicket, now);
    }

    @Transactional(rollbackFor = Exception.class)
    public void completeChangeRefund(TicketChange change, BigDecimal refundAmount, LocalDateTime now) {
        orderRefundService.applyChangeRefund(new OrderChangeLedgerCommand(change.orderNumber(),
                change.refundRequestNo(), change.ticketId(), change.ticketCode(), refundAmount, now));
        if (changes.markRefundSuccess(change.id()) == 0) {
            throw new IllegalStateException("改签退差状态更新失败 changeNo=" + change.changeNo());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void completeLateRefund(TicketChange change, LocalDateTime now) {
        if (changes.markRefundSuccess(change.id()) == 0) {
            throw new IllegalStateException("改签迟到支付退款状态更新失败 changeNo=" + change.changeNo());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void failChangeRefund(TicketChange change, BigDecimal partialSuccessAmount, String reason,
                                 LocalDateTime now) {
        // 明确失败前先把已成功的子退款记入订单净实付，避免部分退款后台账口径与资金不一致
        if (partialSuccessAmount != null && partialSuccessAmount.signum() > 0) {
            orderRefundService.applyChangeRefund(new OrderChangeLedgerCommand(change.orderNumber(),
                    change.refundRequestNo(), change.ticketId(), change.ticketCode(), partialSuccessAmount, now));
        }
        if (changes.markRefundFailed(change.id(), reason) == 0) {
            throw new IllegalStateException("改签退差失败状态更新失败 changeNo=" + change.changeNo());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void fail(TicketChange change, String reason, LocalDateTime now) {
        tickets.revertChange(change.ticketId());
        changes.markFailed(change.id(), reason, now);
    }

    @Transactional(rollbackFor = Exception.class)
    public void cancelPending(TicketChange change, String reason, LocalDateTime now) {
        if (!tickets.revertChange(change.ticketId())) {
            throw new IllegalStateException("电子票改签状态回滚失败 ticketCode=" + change.ticketCode());
        }
        if (changes.markFailedFromPending(change.id(), reason, now) == 0) {
            throw new IllegalStateException("待补款改签取消失败 changeNo=" + change.changeNo());
        }
    }
}
