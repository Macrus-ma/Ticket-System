package com.ticket.ticket.domain.model;

import java.time.LocalDateTime;

/**
 * 核销员授权：programId=0 表示不限节目，showTimeId=0 表示不限场次；只按启用的授权放行。
 */
public record TicketVerifierAssignment(
        Long id,
        Long userId,
        Long programId,
        Long showTimeId,
        Integer enabled,
        Long createdBy,
        LocalDateTime createTime
) {
}
