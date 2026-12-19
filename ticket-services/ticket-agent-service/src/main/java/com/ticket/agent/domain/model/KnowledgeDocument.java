package com.ticket.agent.domain.model;

/**
 * 知识库版本文档（原始 Markdown 正文）。片段由文档按标题/水平线切分而来，
 * 文档与片段都归属某个不可变版本。
 */
public record KnowledgeDocument(
        Long id,
        Long versionId,
        String docKey,
        String title,
        String content
) {
}
