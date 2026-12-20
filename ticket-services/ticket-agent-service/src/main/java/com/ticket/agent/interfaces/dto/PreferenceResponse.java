package com.ticket.agent.interfaces.dto;

import java.time.LocalDateTime;

/**
 * 用户偏好列表项，expiresAt 为该偏好自身的过期时间。
 */
public record PreferenceResponse(
        String id,
        String content,
        LocalDateTime expiresAt
) {
}
