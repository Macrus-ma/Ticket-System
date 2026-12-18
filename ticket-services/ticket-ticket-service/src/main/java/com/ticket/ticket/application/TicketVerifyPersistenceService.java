package com.ticket.ticket.application;

import com.ticket.ticket.domain.model.TicketVerifyLog;
import com.ticket.ticket.domain.repository.TicketRepository;
import com.ticket.ticket.domain.repository.TicketVerifyLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 核销/撤销的本地事务：票状态条件更新与审计日志同成同败。
 */
@Service
public class TicketVerifyPersistenceService {

    private final TicketRepository tickets;
    private final TicketVerifyLogRepository logs;

    public TicketVerifyPersistenceService(TicketRepository tickets, TicketVerifyLogRepository logs) {
        this.tickets = tickets;
        this.logs = logs;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean tryVerify(Long ticketId, String ticketCode, String orderNumber, Long operatorId,
                             String clientIp, LocalDateTime now) {
        if (!tickets.markUsed(ticketId, now)) {
            return false;
        }
        logs.insert(new TicketVerifyLog(null, ticketId, ticketCode, orderNumber, operatorId,
                TicketVerifyLog.ACTION_VERIFY, TicketVerifyLog.RESULT_SUCCESS, "", "", null,
                clientIp, now));
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean tryRevoke(Long ticketId, String ticketCode, String orderNumber, Long operatorId,
                             String clientIp, Long relatedLogId, String reason, LocalDateTime now) {
        if (!tickets.revokeUsed(ticketId)) {
            return false;
        }
        logs.insert(new TicketVerifyLog(null, ticketId, ticketCode, orderNumber, operatorId,
                TicketVerifyLog.ACTION_REVOKE, TicketVerifyLog.RESULT_REVERSED, "", reason, relatedLogId,
                clientIp, now));
        return true;
    }
}
