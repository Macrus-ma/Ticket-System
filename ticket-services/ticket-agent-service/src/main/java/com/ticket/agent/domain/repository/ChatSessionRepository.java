package com.ticket.agent.domain.repository;

import com.ticket.agent.domain.model.ChatSession;
import com.ticket.agent.domain.model.ConversationStat;

import java.util.List;

/**
 * 会话仓储。应用层只能依赖该接口，持久化细节由 infrastructure 实现。
 */
public interface ChatSessionRepository {

    void save(ChatSession session);

    ChatSession findByChatId(String chatId);

    List<ChatSession> listByUser(Long userId, int limit);

    void deleteByChatId(String chatId);

    List<ConversationStat> listConversationStats(int limit);
}
