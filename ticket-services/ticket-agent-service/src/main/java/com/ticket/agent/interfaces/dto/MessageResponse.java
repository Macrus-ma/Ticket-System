package com.ticket.agent.interfaces.dto;

import java.time.LocalDateTime;

/**
 * 会话消息列表项。
 */
public record MessageResponse(
        Long id,
        String role,
        String content,
        Integer tokenCount,
        LocalDateTime createTime
) {
}
