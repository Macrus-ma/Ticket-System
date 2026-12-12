package com.ticket.agent.domain.model;

import java.time.LocalDateTime;

/**
 * 会话维度统计结果（会话数、消息数、最后活跃时间）。
 */
public record ConversationStat(
        String chatId,
        String type,
        String title,
        long messageCount,
        LocalDateTime lastTime
) {
}
