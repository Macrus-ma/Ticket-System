package com.ticket.agent.vo;

import java.time.LocalDateTime;

/**
 * 会话列表项。
 */
public record SessionResponse(
        String chatId,
        String type,
        String title,
        LocalDateTime createTime
) {
}
