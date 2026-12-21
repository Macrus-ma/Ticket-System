package com.ticket.agent.vo;

/** 知识库运行状态：当前 active 版本与索引基础配置 */
public record KnowledgeStatusResponse(
        KnowledgeVersionResponse activeVersion,
        int versionCount,
        boolean esConfigured,
        String esIndexPrefix
) {
}
