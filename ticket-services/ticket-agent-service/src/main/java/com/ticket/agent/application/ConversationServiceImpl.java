package com.ticket.agent.application;

import com.ticket.agent.domain.model.ChatSession;
import com.ticket.agent.domain.repository.ChatMessageRepository;
import com.ticket.agent.domain.repository.ChatSessionRepository;
import com.ticket.agent.interfaces.dto.MessageResponse;
import com.ticket.agent.interfaces.dto.SessionResponse;
import com.ticket.agent.application.ConversationService;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 会话与消息查询用例。所有操作都校验会话归属，防止越权读取他人会话。
 */
@Service
public class ConversationServiceImpl implements ConversationService {

    private static final int SESSION_LIMIT = 50;

    private final ChatSessionRepository chatSessionRepository;

    private final ChatMessageRepository chatMessageRepository;

    public ConversationServiceImpl(ChatSessionRepository chatSessionRepository,
                                          ChatMessageRepository chatMessageRepository) {
        this.chatSessionRepository = chatSessionRepository;
        this.chatMessageRepository = chatMessageRepository;
    }

    @Override
    public List<SessionResponse> listSessions(Long userId) {
        return chatSessionRepository.listByUser(userId, SESSION_LIMIT).stream().
                map(this::toSessionResponse).
                toList();
    }

    @Override
    public List<MessageResponse> listMessages(String chatId, Long userId) {
        requireOwnedSession(chatId, userId);
        return chatMessageRepository.listByChatId(chatId).stream().
                map(message -> new MessageResponse(message.id(), message.role(), message.content(),
                        message.tokenCount(), message.createTime())).
                toList();
    }

    @Override
    public void deleteSession(String chatId, Long userId) {
        requireOwnedSession(chatId, userId);
        chatSessionRepository.deleteByChatId(chatId);
    }

    private void requireOwnedSession(String chatId, Long userId) {
        // 用一条 Optional 链同时表达「会话存在」与「归属当前用户」，防止越权读取他人会话
        chatSessionRepository.findByChatId(chatId).
                filter(session -> session.userId().equals(userId)).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "会话不存在或不属于当前用户"));
    }

    private SessionResponse toSessionResponse(ChatSession session) {
        return new SessionResponse(session.chatId(), session.type(), session.title(), session.createTime());
    }
}
