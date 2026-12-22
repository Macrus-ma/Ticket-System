package com.ticket.agent.entity;

import java.time.LocalDateTime;

/**
 * 工具结果归档领域模型。encryptedRawPayload 只用于后台运维解密，不返回模型。
 */
public record ToolArchiveEntry(
        Long id,
        String handle,
        Long userId,
        String chatId,
        String traceId,
        String assistantType,
        String toolName,
        String status,
        String summary,
        String maskedPayload,
        String encryptedRawPayload,
        LocalDateTime createdAt,
        LocalDateTime expiresAt
) {
}
