package com.ticket.agent.repository;

import com.ticket.agent.entity.ChatMessage;

import java.util.List;

/**
 * 会话消息仓储。按 chatId + 时间查询，历史消息数量由应用层配置上限控制。
 */
public interface ChatMessageRepository {

    void save(ChatMessage message);

    List<ChatMessage> listByChatId(String chatId);

    /**
     * 取最近 limit 条消息，返回结果按时间升序，便于直接拼进 Prompt。
     */
    List<ChatMessage> listRecent(String chatId, int limit);
}
