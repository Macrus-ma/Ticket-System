package com.ticket.agent.service;

import com.ticket.agent.dto.ChatRequest;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

public interface ChatStreamService {

    SseEmitter streamChat(ChatRequest request, Long userId, String traceId);
}
