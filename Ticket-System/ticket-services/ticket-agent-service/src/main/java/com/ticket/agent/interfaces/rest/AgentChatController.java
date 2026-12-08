package com.ticket.agent.interfaces.rest;

import com.ticket.agent.application.ChatApplicationService;
import com.ticket.agent.application.ConversationApplicationService;
import com.ticket.agent.interfaces.dto.ChatRequest;
import com.ticket.agent.interfaces.dto.ChatSyncResponse;
import com.ticket.agent.interfaces.dto.MessageResponse;
import com.ticket.agent.interfaces.dto.SessionResponse;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.util.TraceUtils;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * 聊天与会话接口。userId 只从网关注入的 Header 读取，禁止从请求体伪造。
 */
@RestController
@RequestMapping("/agent")
public class AgentChatController {

    private final ChatApplicationService chatApplicationService;

    private final ConversationApplicationService conversationApplicationService;

    public AgentChatController(ChatApplicationService chatApplicationService,
                               ConversationApplicationService conversationApplicationService) {
        this.chatApplicationService = chatApplicationService;
        this.conversationApplicationService = conversationApplicationService;
    }

    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@Valid @RequestBody ChatRequest request) {
        return chatApplicationService.streamChat(request, UserContext.requireUserId(),
                TraceUtils.currentTraceIdOrEmpty());
    }

    @PostMapping("/chat/sync")
    public Result<ChatSyncResponse> chatSync(@Valid @RequestBody ChatRequest request) {
        return Result.ok(chatApplicationService.syncChat(request, UserContext.requireUserId(),
                TraceUtils.currentTraceIdOrEmpty()));
    }

    @GetMapping("/chat/sessions")
    public Result<List<SessionResponse>> listSessions() {
        return Result.ok(conversationApplicationService.listSessions(UserContext.requireUserId()));
    }

    @GetMapping("/chat/sessions/{chatId}/messages")
    public Result<List<MessageResponse>> listMessages(@PathVariable("chatId") String chatId) {
        return Result.ok(conversationApplicationService.listMessages(chatId, UserContext.requireUserId()));
    }

    @DeleteMapping("/chat/sessions/{chatId}")
    public Result<Void> deleteSession(@PathVariable("chatId") String chatId) {
        conversationApplicationService.deleteSession(chatId, UserContext.requireUserId());
        return Result.ok();
    }
}
