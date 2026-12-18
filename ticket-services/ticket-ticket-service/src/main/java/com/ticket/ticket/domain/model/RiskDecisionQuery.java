package com.ticket.ticket.domain.model;

import java.time.LocalDateTime;

/**
 * 风控决策审计查询条件，null 表示不过滤。
 */
public record RiskDecisionQuery(
        Long userId,
        String orderNumber,
        String decision,
        LocalDateTime from,
        LocalDateTime to
) {
}
