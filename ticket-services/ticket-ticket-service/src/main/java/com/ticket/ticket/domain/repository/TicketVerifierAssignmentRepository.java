package com.ticket.ticket.domain.repository;

import com.ticket.ticket.domain.model.TicketVerifierAssignment;

import java.util.List;
import java.util.Optional;

public interface TicketVerifierAssignmentRepository {

    Optional<TicketVerifierAssignment> findById(Long id);

    Optional<TicketVerifierAssignment> findByScope(Long userId, Long programId, Long showTimeId);

    boolean existsActive(Long userId, Long programId, Long showTimeId);

    void insert(TicketVerifierAssignment assignment);

    void updateEnabled(Long id, int enabled);

    List<TicketVerifierAssignment> list(Long userId);
}
