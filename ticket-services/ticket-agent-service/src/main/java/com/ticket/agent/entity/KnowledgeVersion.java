package com.ticket.agent.entity;

import com.ticket.agent.enums.KnowledgeVersionStatus;

import java.time.LocalDateTime;

/**
 * 知识库版本元数据。版本、文档与片段一经创建不可修改内容，只能重建索引或切换 active 版本，
 * 这样回滚时能直接复用已持久化的片段与向量。
 */
public record KnowledgeVersion(
        Long id,
        int versionNo,
        KnowledgeVersionStatus status,
        String description,
        int chunkCount,
        String embeddingProvider,
        String embeddingModel,
        int embeddingDimensions,
        Long createdBy,
        LocalDateTime publishedAt,
        LocalDateTime createTime
) {

    /**
     * 索引 mapping 版本后缀。title/content 使用 ES 内置 cjk analyzer，旧索引（无后缀）沿用旧 analyzer，
     * 因此索引名必须带 mapping 版本，避免发布/回滚/评测静默复用旧映射；升级后需对已发布版本执行重建索引。
     */
    public static final String INDEX_MAPPING_VERSION = "cjk";

    /** 该版本在 ES 中的索引名；版本号唯一，回滚直接复用同名索引 */
    public String indexName(String prefix) {
        return prefix + "-v" + versionNo + "-" + INDEX_MAPPING_VERSION;
    }
}
