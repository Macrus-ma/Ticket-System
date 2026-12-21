package com.ticket.agent.vo;

import java.util.List;

/** 发布/回滚/重建索引的返回结果与降级警告 */
public record KnowledgeIndexResponse(
        KnowledgeVersionResponse version,
        boolean esIndexed,
        boolean esReused,
        boolean redisSnapshot,
        List<String> warnings
) {

    public KnowledgeIndexResponse {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}
