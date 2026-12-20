package com.ticket.agent.infrastructure.rag;

import com.ticket.agent.domain.model.KnowledgeChunk;

import java.util.List;

/**
 * 关键词召回入口。运行时实现优先走 ES BM25（title^2 + content），
 * ES 未启用、classpath 默认知识库或调用失败时回退到内存 BM25。
 */
public interface KnowledgeKeywordSearcher {

    /**
     * 按关键词相关性召回 TopK 片段，失败或无结果时返回空列表，调用方可继续使用内存关键词检索。
     * 方法名带 Keyword 以区别于 {@link KnowledgeVectorSearcher#search(String, int)}，避免同一实现类返回类型冲突。
     */
    List<KnowledgeChunk> searchKeyword(String query, int limit);
}
