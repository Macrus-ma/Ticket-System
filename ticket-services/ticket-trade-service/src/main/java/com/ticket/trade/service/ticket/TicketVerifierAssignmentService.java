package com.ticket.trade.service.ticket;

import com.ticket.trade.entity.ticket.TicketVerifierAssignment;

import java.util.List;

public interface TicketVerifierAssignmentService {

    List<TicketVerifierAssignment> list(Long userId);

    TicketVerifierAssignment grant(Long userId, Long programId, Long showTimeId);

    TicketVerifierAssignment disable(Long id);
}
