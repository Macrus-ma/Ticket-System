package com.ticket.agent.infrastructure.rag;

import com.ticket.agent.domain.model.StoredKnowledgeChunk;

import java.util.List;

/**
 * Redis 中的当前版本向量快照。快照只包含检索需要的片段、元数据与向量，
 * ES 故障时用它加载内存 SimpleVectorStore，不依赖再次调用 embedding 服务。
 */
public record KnowledgeSnapshot(
        Long versionId,
        int versionNo,
        String embeddingProvider,
        String embeddingModel,
        int dimensions,
        List<StoredKnowledgeChunk> chunks
) {

    public KnowledgeSnapshot {
        chunks = chunks == null ? List.of() : List.copyOf(chunks);
    }
}
