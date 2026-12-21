package com.ticket.trade.repository.ticket;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.trade.entity.ticket.TicketVerifierAssignment;

import java.util.List;
import java.util.Optional;

public interface TicketVerifierAssignmentRepository extends IService<TicketVerifierAssignment> {

    Optional<TicketVerifierAssignment> findByScope(Long userId, Long programId, Long showTimeId);

    boolean existsActive(Long userId, Long programId, Long showTimeId);

    void updateEnabled(Long id, int enabled);

    List<TicketVerifierAssignment> list(Long userId);
}
