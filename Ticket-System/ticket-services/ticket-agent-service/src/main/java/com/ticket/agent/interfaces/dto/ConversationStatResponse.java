package com.ticket.agent.interfaces.dto;

import java.time.LocalDateTime;

/**
 * 会话维度统计项。
 */
public record ConversationStatResponse(
        String chatId,
        String type,
        String title,
        long messageCount,
        LocalDateTime lastTime
) {
}
