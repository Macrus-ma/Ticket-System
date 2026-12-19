package com.ticket.agent.infrastructure.rag;

import com.ticket.agent.domain.model.KnowledgeChunk;

import java.util.List;

/**
 * 向量召回入口。运行时实现走 ES kNN → Redis 快照内存向量 → 关键词降级；
 * 离线单测/评测仍可用 {@link KnowledgeVectorIndex} 的进程内 SimpleVectorStore 实现。
 */
public interface KnowledgeVectorSearcher {

    boolean isReady();

    /** 按向量相似度召回 TopK 片段，失败或无结果时返回空列表，由混合检索退化为关键词 */
    List<VectorHit> search(String query, int topK);

    /** 向量召回结果 */
    record VectorHit(KnowledgeChunk chunk, double similarity) {
    }
}
