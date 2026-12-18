package com.ticket.ticket.domain.model;

/**
 * 风控规则定义。paramsJson 由规则引擎按 ruleType 解析，减少规则类型的列结构耦合。
 */
public record RiskRule(
        Long id,
        String ruleCode,
        String ruleName,
        String ruleType,
        String paramsJson,
        String action,
        Integer priority,
        Boolean enabled,
        String description
) {
}
