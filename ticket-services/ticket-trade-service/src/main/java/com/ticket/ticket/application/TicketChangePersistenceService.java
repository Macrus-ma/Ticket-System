package com.ticket.ticket.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.model.TicketChange;
import com.ticket.ticket.domain.repository.TicketChangeRepository;
import com.ticket.ticket.domain.repository.TicketRepository;
import com.ticket.trade.notification.application.NotificationOutboxService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 改签本地事务边界：冻结票与写改签申请同成同败；完成时票面更新与改签单成功同成同败。
 */
@Service
@RequiredArgsConstructor
public class TicketChangePersistenceService {

    private final TicketRepository tickets;
    private final TicketChangeRepository changes;
    private final NotificationOutboxService notificationOutbox;

    @Transactional(rollbackFor = Exception.class)
    public void create(Ticket ticket, TicketChange change) {
        if (!tickets.beginChange(ticket.id())) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED,
                    "电子票当前状态不支持改签，或已改签过一次");
        }
        changes.insert(change);
    }

    @Transactional(rollbackFor = Exception.class)
    public void complete(TicketChange change, Ticket changedTicket, LocalDateTime now) {
        if (!tickets.completeChange(changedTicket)) {
            throw new IllegalStateException("电子票改签落库失败 ticketCode=" + change.ticketCode());
        }
        if (changes.markSuccess(change.id(), now) == 0) {
            throw new IllegalStateException("改签单状态更新失败 changeNo=" + change.changeNo());
        }
        notificationOutbox.appendTicketChanged(change, changedTicket, now);
    }

    @Transactional(rollbackFor = Exception.class)
    public void fail(TicketChange change, String reason, LocalDateTime now) {
        tickets.revertChange(change.ticketId());
        changes.markFailed(change.id(), reason, now);
    }
}
