package com.ticket.agent.application;

import com.ticket.agent.interfaces.dto.ChatRequest;
import com.ticket.agent.interfaces.dto.ChatSyncResponse;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

public interface ChatService {

    SseEmitter streamChat(ChatRequest request, Long userId, String traceId);

    ChatSyncResponse syncChat(ChatRequest request, Long userId, String traceId);

    /** 用户批准写操作确认单：返回的 SSE 流会执行被确认的工具并继续生成最终回答。 */
    SseEmitter approveConfirmation(String confirmationId, Long userId, String traceId);

    /** 用户取消写操作确认单：不执行工具，只把取消记录写入会话。 */
    void rejectConfirmation(String confirmationId, Long userId);
}
