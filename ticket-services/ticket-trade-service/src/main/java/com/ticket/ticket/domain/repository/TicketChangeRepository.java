package com.ticket.ticket.domain.repository;

import com.ticket.ticket.domain.model.TicketChange;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface TicketChangeRepository {

    void insert(TicketChange change);

    Optional<TicketChange> findByChangeNo(String changeNo);

    Optional<TicketChange> findLatestByTicketId(Long ticketId);

    List<TicketChange> findDue(LocalDateTime now, int limit);

    int markSuccess(Long id, LocalDateTime completedAt);

    int markFailed(Long id, String failReason, LocalDateTime completedAt);

    int markRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason);
}
