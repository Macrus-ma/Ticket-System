package com.ticket.ticket.domain.service;

import java.util.List;

/**
 * 一次下单在风控规则评估时已知的事实。
 *
 * @param quantity          本次购买票数
 * @param accountAgeDays    账号注册天数，未知时为 null
 * @param idHashes          本次所有观演人证件号哈希
 * @param blacklistReason   命中黑名单的原因，未命中为 null
 */
public record RiskFacts(
        int quantity,
        Integer accountAgeDays,
        List<String> idHashes,
        String blacklistReason
) {
}
