package com.ticket.trade.service.impl.ticket;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.dto.order.OrderChangeLedgerCommand;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.entity.ticket.TicketChange;
import com.ticket.trade.repository.ticket.TicketChangeRepository;
import com.ticket.trade.repository.ticket.TicketRepository;
import com.ticket.trade.service.impl.notification.NotificationOutboxService;
import com.ticket.trade.service.order.OrderRefundService;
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

    private final TicketRepository ticketRepository;
    private final TicketChangeRepository ticketChangeRepository;
    private final NotificationOutboxService notificationOutboxService;
    private final OrderRefundService orderRefundService;

    @Transactional(rollbackFor = Exception.class)
    public void create(Ticket ticket, TicketChange change) {
        if (!ticketRepository.beginChange(ticket.getId())) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED,
                    "电子票当前状态不支持改签，或已改签过一次");
        }
        ticketChangeRepository.save(change);
    }

    @Transactional(rollbackFor = Exception.class)
    public void complete(TicketChange change, Ticket changedTicket, LocalDateTime now, BigDecimal supplementAmount) {
        if (!ticketRepository.completeChange(changedTicket)) {
            throw new IllegalStateException("电子票改签落库失败 ticketCode=" + change.getTicketCode());
        }
        if (ticketChangeRepository.markSuccess(change.getId(), now) == 0) {
            throw new IllegalStateException("改签单状态更新失败 changeNo=" + change.getChangeNo());
        }
        if (supplementAmount != null && supplementAmount.signum() > 0) {
            orderRefundService.applyChangeSupplement(new OrderChangeLedgerCommand(change.getOrderNumber(),
                    change.getChangeNo(), change.getTicketId(), change.getTicketCode(), supplementAmount, now));
        }
        notificationOutboxService.appendTicketChanged(change, changedTicket, now);
    }

    @Transactional(rollbackFor = Exception.class)
    public void completeChangeRefund(TicketChange change, BigDecimal refundAmount, LocalDateTime now) {
        orderRefundService.applyChangeRefund(new OrderChangeLedgerCommand(change.getOrderNumber(),
                change.getRefundRequestNo(), change.getTicketId(), change.getTicketCode(), refundAmount, now));
        if (ticketChangeRepository.markRefundSuccess(change.getId()) == 0) {
            throw new IllegalStateException("改签退差状态更新失败 changeNo=" + change.getChangeNo());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void completeLateRefund(TicketChange change, LocalDateTime now) {
        if (ticketChangeRepository.markRefundSuccess(change.getId()) == 0) {
            throw new IllegalStateException("改签迟到支付退款状态更新失败 changeNo=" + change.getChangeNo());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void failChangeRefund(TicketChange change, BigDecimal partialSuccessAmount, String reason,
                                 LocalDateTime now) {
        // 明确失败前先把已成功的子退款记入订单净实付，避免部分退款后台账口径与资金不一致
        if (partialSuccessAmount != null && partialSuccessAmount.signum() > 0) {
            orderRefundService.applyChangeRefund(new OrderChangeLedgerCommand(change.getOrderNumber(),
                    change.getRefundRequestNo(), change.getTicketId(), change.getTicketCode(), partialSuccessAmount, now));
        }
        if (ticketChangeRepository.markRefundFailed(change.getId(), reason) == 0) {
            throw new IllegalStateException("改签退差失败状态更新失败 changeNo=" + change.getChangeNo());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void fail(TicketChange change, String reason, LocalDateTime now) {
        ticketRepository.revertChange(change.getTicketId());
        ticketChangeRepository.markFailed(change.getId(), reason, now);
    }

    @Transactional(rollbackFor = Exception.class)
    public void cancelPending(TicketChange change, String reason, LocalDateTime now) {
        if (!ticketRepository.revertChange(change.getTicketId())) {
            throw new IllegalStateException("电子票改签状态回滚失败 ticketCode=" + change.getTicketCode());
        }
        if (ticketChangeRepository.markFailedFromPending(change.getId(), reason, now) == 0) {
            throw new IllegalStateException("待补款改签取消失败 changeNo=" + change.getChangeNo());
        }
    }
}
