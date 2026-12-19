package com.ticket.ticket.domain.service;

/**
 * 一条规则命中明细，写入风控决策审计。
 */
public record RiskHit(
        String ruleCode,
        String ruleName,
        String action,
        String description
) {
}
