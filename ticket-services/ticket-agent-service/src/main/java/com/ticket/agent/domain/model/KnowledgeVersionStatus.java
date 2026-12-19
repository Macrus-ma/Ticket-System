package com.ticket.agent.domain.model;

/**
 * 知识库版本状态。ACTIVE 全局最多一个，由发布/回滚事务原子切换；DRAFT 可继续编辑后发布，
 * RETIRED 为历史版本，可被回滚重新激活。
 */
public enum KnowledgeVersionStatus {
    DRAFT,
    ACTIVE,
    RETIRED
}
