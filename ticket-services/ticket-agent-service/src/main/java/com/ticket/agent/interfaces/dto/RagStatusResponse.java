package com.ticket.agent.interfaces.dto;

/**
 * RAG/reranker 运行状态：供运维确认 ES cjk 索引是否就绪、CE 是否真正启用。
 */
public record RagStatusResponse(
        boolean esConfigured,
        Long activeVersionId,
        int activeVersionNo,
        String activeIndexName,
        String indexMappingVersion,
        Boolean esIndexReady,
        String retrievalMode,
        boolean rerankerEnabled,
        boolean rerankerActive,
        String rerankerModelPath,
        String rerankerTokenizerPath
) {
}
