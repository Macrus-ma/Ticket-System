package com.ticket.agent.service;

import com.ticket.agent.dto.ChatRequest;
import com.ticket.agent.vo.ChatSyncResponse;

public interface ChatSyncService {

    ChatSyncResponse syncChat(ChatRequest request, Long userId, String traceId);
}
