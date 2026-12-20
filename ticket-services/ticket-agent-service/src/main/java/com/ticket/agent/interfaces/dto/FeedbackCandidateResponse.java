package com.ticket.agent.interfaces.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 反思/评测候选样本：反馈本身、最近消息与问题、知识版本、工具轨迹。
 */
public record FeedbackCandidateResponse(
        Long id,
        String traceId,
        String chatId,
        Long userId,
        int rating,
        String knowledgeVersion,
        String toolTrace,
        String comment,
        LocalDateTime createTime,
        String latestQuestion,
        List<MessageResponse> recentMessages
) {

    public FeedbackCandidateResponse {
        recentMessages = recentMessages == null ? List.of() : List.copyOf(recentMessages);
    }
}
