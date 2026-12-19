package com.ticket.agent.interfaces.dto;

import java.time.LocalDateTime;

/** 知识库版本列表项 */
public record KnowledgeVersionResponse(
        Long id,
        int versionNo,
        String status,
        boolean active,
        String description,
        int chunkCount,
        String embeddingProvider,
        String embeddingModel,
        int embeddingDimensions,
        Long createdBy,
        LocalDateTime publishedAt,
        LocalDateTime createTime
) {
}
