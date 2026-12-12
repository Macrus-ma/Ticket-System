package com.ticket.agent.domain.model;

/**
 * 规则知识库分块。keywords 在加载时根据标题与正文关键词表生成，供无模型时的关键词检索使用。
 */
public record KnowledgeChunk(
        String title,
        String content,
        String keywords,
        String source
) {
}
