package com.ticket.agent.domain.model;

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

    /** 该版本在 ES 中的索引名；版本号唯一，回滚直接复用同名索引 */
    public String indexName(String prefix) {
        return prefix + "-v" + versionNo;
    }
}
