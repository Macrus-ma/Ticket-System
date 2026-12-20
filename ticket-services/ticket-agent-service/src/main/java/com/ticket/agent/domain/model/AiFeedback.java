package com.ticket.agent.domain.model;

import java.time.LocalDateTime;

/**
 * 用户对一次助手回答的显式反馈。rating 只允许 1（有用）或 -1（没用），
 * knowledgeVersion 与 toolTrace 记录反馈当时的上下文，供后续反思/评测导出样本。
 */
public record AiFeedback(
        Long id,
        String traceId,
        String chatId,
        Long userId,
        int rating,
        String knowledgeVersion,
        String toolTrace,
        String comment,
        LocalDateTime createTime
) {
}
