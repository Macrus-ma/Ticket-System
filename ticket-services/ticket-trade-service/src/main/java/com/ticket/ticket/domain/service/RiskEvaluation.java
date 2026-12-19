package com.ticket.ticket.domain.service;

import java.util.List;

/**
 * 风控评估结果：REJECT > CHALLENGE > ALLOW，命中明细按规则优先级收集。
 */
public record RiskEvaluation(
        String decision,
        List<RiskHit> hits
) {

    public static final String ALLOW = "ALLOW";
    public static final String CHALLENGE = "CHALLENGE";
    public static final String REJECT = "REJECT";
}
