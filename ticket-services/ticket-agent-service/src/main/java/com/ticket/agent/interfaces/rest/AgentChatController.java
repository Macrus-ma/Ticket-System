package com.ticket.agent.interfaces.rest;

import com.ticket.agent.application.ChatApplicationService;
import com.ticket.agent.application.ConversationApplicationService;
import com.ticket.agent.application.RagApplicationService;
import com.ticket.agent.interfaces.dto.ChatRequest;
import com.ticket.agent.interfaces.dto.ChatSyncResponse;
import com.ticket.agent.interfaces.dto.MessageResponse;
import com.ticket.agent.interfaces.dto.ModelInfoResponse;
import com.ticket.agent.interfaces.dto.RagSearchResponse;
import com.ticket.agent.interfaces.dto.SessionResponse;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.util.TraceUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * 聊天与会话接口。userId 只从网关注入的 Header 读取，禁止从请求体伪造。
 */
@Tag(name = "AI 助手", description = "三个助手（贴心/规则/运维）共用：流式聊天、会话历史、模型切换、RAG 检索调试")
@RestController
@RequestMapping("/agent")
public class AgentChatController {

    private final ChatApplicationService chatApplicationService;

    private final ConversationApplicationService conversationApplicationService;

    private final RagApplicationService ragApplicationService;

    public AgentChatController(ChatApplicationService chatApplicationService,
                               ConversationApplicationService conversationApplicationService,
                               RagApplicationService ragApplicationService) {
        this.chatApplicationService = chatApplicationService;
        this.conversationApplicationService = conversationApplicationService;
        this.ragApplicationService = ragApplicationService;
    }

    /** 可切换的模型清单（多模型能力） */
    @Operation(summary = "可切换的模型清单", description = "返回每个模型的可用状态；请求体 model 字段传 id 即可切换，不可用模型自动回退默认")
    @GetMapping("/models")
    public Result<List<ModelInfoResponse>> models() {
        return Result.ok(ragApplicationService.models());
    }

    /** 混合检索调试接口（RAG v2）：返回检索模式与每个片段的分数明细 */
    @Operation(summary = "混合检索调试", description = "返回检索模式、每个片段的向量分/关键词分/融合分，用来调 RAG 参数")
    @GetMapping("/rag/search")
    public Result<RagSearchResponse> ragSearch(@RequestParam("q") String query) {
        return Result.ok(ragApplicationService.search(query));
    }

    @Operation(summary = "流式聊天（SSE）", description = "三个助手共用；assistantType 区分贴心/规则/运维，返回 text/event-stream")
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@Valid @RequestBody ChatRequest request) {
        return chatApplicationService.streamChat(request, UserContext.requireUserId(),
                TraceUtils.currentTraceIdOrEmpty());
    }

    @Operation(summary = "同步聊天", description = "不流式，一次性返回完整回答；压测与脚本调用用这个")
    @PostMapping("/chat/sync")
    public Result<ChatSyncResponse> chatSync(@Valid @RequestBody ChatRequest request) {
        return Result.ok(chatApplicationService.syncChat(request, UserContext.requireUserId(),
                TraceUtils.currentTraceIdOrEmpty()));
    }

    @Operation(summary = "我的会话列表", description = "按最近活跃时间倒序")
    @GetMapping("/chat/sessions")
    public Result<List<SessionResponse>> listSessions() {
        return Result.ok(conversationApplicationService.listSessions(UserContext.requireUserId()));
    }

    @Operation(summary = "会话消息列表", description = "只能查自己的会话；返回用户与助手消息")
    @GetMapping("/chat/sessions/{chatId}/messages")
    public Result<List<MessageResponse>> listMessages(@PathVariable("chatId") String chatId) {
        return Result.ok(conversationApplicationService.listMessages(chatId, UserContext.requireUserId()));
    }

    @Operation(summary = "删除会话", description = "逻辑删除自己的会话")
    @DeleteMapping("/chat/sessions/{chatId}")
    public Result<Void> deleteSession(@PathVariable("chatId") String chatId) {
        conversationApplicationService.deleteSession(chatId, UserContext.requireUserId());
        return Result.ok();
    }
}
