package com.ticket.ticket.domain.model;

/**
 * 节目级购票/核销规则覆盖；空值表示使用全局默认。
 */
public record PurchaseRule(
        Long programId,
        Integer maxPerAccount,
        Integer maxPerId,
        Integer verifyEarlyMinutes,
        Integer verifyLateMinutes
) {
}
