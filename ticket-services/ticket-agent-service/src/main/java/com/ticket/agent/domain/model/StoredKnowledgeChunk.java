package com.ticket.agent.domain.model;

import java.util.List;

/**
 * 持久化的知识片段及其向量。向量随片段存 MySQL，发布后 ES 与 Redis 快照都从这份数据重建，
 * 因此回滚和重建索引不需要再次调用 embedding 模型。
 */
public record StoredKnowledgeChunk(
        Long id,
        Long versionId,
        Long documentId,
        int chunkIndex,
        String title,
        String content,
        String keywords,
        String source,
        String contentHash,
        List<Float> embedding
) {

    public StoredKnowledgeChunk {
        embedding = embedding == null ? List.of() : List.copyOf(embedding);
    }

    public KnowledgeChunk toKnowledgeChunk() {
        return new KnowledgeChunk(title, content, keywords, source);
    }

    /** 重建索引时只需要元数据与向量 */
    public StoredKnowledgeChunk withEmbedding(List<Float> newEmbedding) {
        return new StoredKnowledgeChunk(id, versionId, documentId, chunkIndex, title, content, keywords, source,
                contentHash, newEmbedding);
    }
}
