package com.ticket.agent.application;

import com.ticket.agent.interfaces.dto.MessageResponse;
import com.ticket.agent.interfaces.dto.SessionResponse;

import java.util.List;

public interface ConversationService {

    List<SessionResponse> listSessions(Long userId);

    List<MessageResponse> listMessages(String chatId, Long userId);

    void deleteSession(String chatId, Long userId);
}
