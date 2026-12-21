package com.ticket.agent.service;

import com.ticket.agent.vo.MessageResponse;
import com.ticket.agent.vo.SessionResponse;

import java.util.List;

public interface ConversationService {

    List<SessionResponse> listSessions(Long userId);

    List<MessageResponse> listMessages(String chatId, Long userId);

    void deleteSession(String chatId, Long userId);
}
