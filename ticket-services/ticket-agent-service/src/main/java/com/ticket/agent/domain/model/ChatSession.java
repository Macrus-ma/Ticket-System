package com.ticket.agent.domain.model;

import java.time.LocalDateTime;

/**
 * AI 会话领域模型。chatId 是业务唯一键（前端可见），id 是雪花主键。
 */
public record ChatSession(
        Long id,
        String chatId,
        Long userId,
        String type,
        String title,
        LocalDateTime createTime,
        LocalDateTime updateTime
) {
}
