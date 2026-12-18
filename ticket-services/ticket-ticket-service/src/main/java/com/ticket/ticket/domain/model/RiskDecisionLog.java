package com.ticket.ticket.domain.model;

import java.time.LocalDateTime;

/**
 * 风控决策审计记录，拒绝/挑战/放行都落库，供事后追溯与规则调参。
 */
public record RiskDecisionLog(
        Long id,
        String orderNumber,
        Long userId,
        String decision,
        String ruleHits,
        String clientIp,
        String deviceHash,
        boolean captchaVerified,
        LocalDateTime createTime
) {
}
