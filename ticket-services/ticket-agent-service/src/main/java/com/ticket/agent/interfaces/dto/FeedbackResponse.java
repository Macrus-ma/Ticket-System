package com.ticket.agent.interfaces.dto;

import java.time.LocalDateTime;

/**
 * 反馈提交/列表项。
 */
public record FeedbackResponse(
        Long id,
        String traceId,
        String chatId,
        int rating,
        String knowledgeVersion,
        String toolTrace,
        String comment,
        LocalDateTime createTime
) {
}
