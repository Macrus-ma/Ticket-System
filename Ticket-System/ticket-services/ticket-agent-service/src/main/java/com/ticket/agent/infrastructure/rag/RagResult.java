package com.ticket.agent.infrastructure.rag;

import com.ticket.agent.domain.model.KnowledgeChunk;

import java.util.List;

/** 混合检索结果：检索模式 + 片段（带分数，便于调试与观测）。 */
public record RagResult(RagMode mode, List<RetrievedChunk> chunks) {

    public RagResult {
        chunks = chunks == null ? List.of() : List.copyOf(chunks);
    }

    public List<KnowledgeChunk> knowledgeChunks() {
        return chunks.stream().map(RetrievedChunk::chunk).toList();
    }

    /** 检索模式 */
    public enum RagMode {
        /** 仅关键词 BM25（rag.version=1，或向量索引不可用时的兜底） */
        KEYWORD,
        /** 向量 + 关键词混合召回 + RRF 融合 + 重排 */
        HYBRID
    }

    /**
     * 单个命中片段。
     *
     * @param score           最终排序分（重排分或 RRF 分）
     * @param coverage        查询词覆盖率（0~1）
     * @param vectorSimilarity 向量余弦相似度（0~1，关键词模式为 0）
     * @param rrfScore        RRF 融合分
     */
    public record RetrievedChunk(KnowledgeChunk chunk, double score, double coverage,
                                 double vectorSimilarity, double rrfScore) {
    }
}
