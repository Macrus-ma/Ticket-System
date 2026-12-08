package com.ticket.agent.interfaces.dto;

/**
 * 非流式聊天响应，便于接口测试与前端兜底重试。
 */
public record ChatSyncResponse(String chatId, String answer) {
}
