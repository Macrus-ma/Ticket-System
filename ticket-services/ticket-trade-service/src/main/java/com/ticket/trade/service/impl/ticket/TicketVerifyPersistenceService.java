package com.ticket.trade.service.impl.ticket;

import com.ticket.trade.entity.ticket.TicketVerifyLog;
import com.ticket.trade.repository.ticket.TicketRepository;
import com.ticket.trade.repository.ticket.TicketVerifyLogRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 核销/撤销的本地事务：票状态条件更新与审计日志同成同败。
 */
@Service
@RequiredArgsConstructor
public class TicketVerifyPersistenceService {

    private final TicketRepository ticketRepository;
    private final TicketVerifyLogRepository ticketVerifyLogRepository;

    @Transactional(rollbackFor = Exception.class)
    public boolean tryVerify(Long ticketId, String ticketCode, String orderNumber, Long operatorId,
                             String clientIp, LocalDateTime now) {
        if (!ticketRepository.markUsed(ticketId, now)) {
            return false;
        }
        ticketVerifyLogRepository.save(TicketVerifyLog.builder().
                ticketId(ticketId).
                ticketCode(nullToEmpty(ticketCode)).
                orderNumber(nullToEmpty(orderNumber)).
                operatorId(operatorId).
                action(TicketVerifyLog.ACTION_VERIFY).
                result(TicketVerifyLog.RESULT_SUCCESS).
                clientIp(nullToEmpty(clientIp)).
                createTime(now).
                build());
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean tryRevoke(Long ticketId, String ticketCode, String orderNumber, Long operatorId,
                             String clientIp, Long relatedLogId, String reason, LocalDateTime now) {
        if (!ticketRepository.revokeUsed(ticketId)) {
            return false;
        }
        ticketVerifyLogRepository.save(TicketVerifyLog.builder().
                ticketId(ticketId).
                ticketCode(ticketCode).
                orderNumber(orderNumber).
                operatorId(operatorId).
                action(TicketVerifyLog.ACTION_REVOKE).
                result(TicketVerifyLog.RESULT_REVERSED).
                reason(nullToEmpty(reason)).
                relatedLogId(relatedLogId).
                clientIp(nullToEmpty(clientIp)).
                createTime(now).
                build());
        return true;
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
