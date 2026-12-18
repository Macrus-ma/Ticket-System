package com.ticket.ticket.domain.repository;

import com.ticket.common.core.api.PageResult;
import com.ticket.ticket.domain.model.TicketVerifyLog;

import java.util.Optional;

public interface TicketVerifyLogRepository {

    void insert(TicketVerifyLog log);

    Optional<TicketVerifyLog> findLatestSuccessVerify(Long ticketId);

    PageResult<TicketVerifyLog> page(String ticketCode, String result, Long operatorId, int page, int size);
}
