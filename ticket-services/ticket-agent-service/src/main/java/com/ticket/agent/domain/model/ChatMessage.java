package com.ticket.agent.domain.model;

import java.time.LocalDateTime;

/**
 * 会话消息。role 只允许 user/assistant/system，与 Spring AI 的消息类型保持一一对应。
 */
public record ChatMessage(
        Long id,
        String chatId,
        String role,
        String content,
        Integer tokenCount,
        LocalDateTime createTime
) {
}
