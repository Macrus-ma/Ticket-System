package com.ticket.agent.application;

import com.ticket.agent.interfaces.dto.ChatRequest;
import com.ticket.agent.interfaces.dto.ChatSyncResponse;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

public interface ChatService {

    SseEmitter streamChat(ChatRequest request, Long userId, String traceId);

    ChatSyncResponse syncChat(ChatRequest request, Long userId, String traceId);
}
