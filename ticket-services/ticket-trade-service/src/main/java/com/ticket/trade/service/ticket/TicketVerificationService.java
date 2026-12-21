package com.ticket.trade.service.ticket;

import com.ticket.common.core.api.PageResult;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.entity.ticket.TicketVerifyLog;

import java.time.LocalDateTime;

public interface TicketVerificationService {

    record VerifiedTicket(Ticket ticket, LocalDateTime verifiedAt) {
    }

    record RevokedTicket(Ticket ticket, LocalDateTime revokedAt, String reason) {
    }

    VerifiedTicket verify(String qrContent, String ticketCode, String holderName, String idLast4,
                                 String clientIp);

    RevokedTicket revoke(String qrContent, String ticketCode, String reason, String clientIp);

    PageResult<TicketVerifyLog> records(String ticketCode, String result, Long operatorFilter,
                                               int page, int size);
}
