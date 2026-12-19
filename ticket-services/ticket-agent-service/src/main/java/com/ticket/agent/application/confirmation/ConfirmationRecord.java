package com.ticket.agent.application.confirmation;

import java.util.List;
import java.util.Map;

/**
 * 写操作两步确认的完整快照：确认单存 Redis 短期保存，用户批准后据此重建工具调用并继续模型对话。
 * 其中消息、工具参数与模型历史保持脱敏状态，piiMapping 是同一请求内的占位符映射，用于输出前还原。
 */
public record ConfirmationRecord(
        String confirmationId,
        Long userId,
        String chatId,
        String traceId,
        String assistantType,
        String modelId,
        String systemPrompt,
        List<ConfirmationMessage> history,
        String userMessage,
        String assistantContent,
        List<ConfirmationToolCall> assistantToolCalls,
        List<ConfirmationItem> items,
        Map<String, String> piiMapping,
        int round,
        long createdAt,
        long expiresAt
) {
}
