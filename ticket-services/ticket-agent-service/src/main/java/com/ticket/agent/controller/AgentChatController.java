package com.ticket.agent.controller;

import com.ticket.agent.dto.ChatRequest;
import com.ticket.agent.service.ChatConfirmationService;
import com.ticket.agent.service.ChatStreamService;
import com.ticket.agent.service.ChatSyncService;
import com.ticket.agent.service.ConversationService;
import com.ticket.agent.service.RagService;
import com.ticket.agent.vo.ChatSyncResponse;
import com.ticket.agent.vo.MessageResponse;
import com.ticket.agent.vo.ModelInfoResponse;
import com.ticket.agent.vo.RagSearchResponse;
import com.ticket.agent.vo.SessionResponse;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.util.TraceUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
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
@RequiredArgsConstructor
public class AgentChatController {

    private final ChatSyncService chatSyncService;

    private final ChatStreamService chatStreamService;

    private final ChatConfirmationService chatConfirmationService;

    private final ConversationService conversationService;

    private final RagService ragService;

    /** 可切换的模型清单（多模型能力） */
    @Operation(summary = "可切换的模型清单", description = "返回每个模型的可用状态；请求体 model 字段传 id 即可切换，不可用模型自动回退默认")
    @GetMapping("/models")
    public Result<List<ModelInfoResponse>> models() {
        return Result.ok(ragService.models());
    }

    /** 混合检索调试接口（RAG v2）：返回检索模式与每个片段的分数明细 */
    @Operation(summary = "混合检索调试", description = "返回检索模式、每个片段的向量分/关键词分/融合分，用来调 RAG 参数")
    @GetMapping("/rag/search")
    public Result<RagSearchResponse> ragSearch(@RequestParam("q") String query) {
        return Result.ok(ragService.search(query));
    }

    @Operation(summary = "流式聊天（SSE）", description = "三个助手共用；请求字段 type 区分贴心/规则/运维（assistant/rule/ops），返回 text/event-stream（message 增量、done 结束）")
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(
            @Valid
            @RequestBody ChatRequest request) {
        return chatStreamService.streamChat(request, UserContext.requireUserId(),
                TraceUtils.currentTraceIdOrEmpty());
    }

    @Operation(summary = "同步聊天", description = "不流式，一次性返回完整回答；压测与脚本调用用这个")
    @PostMapping("/chat/sync")
    public Result<ChatSyncResponse> chatSync(
            @Valid
            @RequestBody ChatRequest request) {
        return Result.ok(chatSyncService.syncChat(request, UserContext.requireUserId(),
                TraceUtils.currentTraceIdOrEmpty()));
    }

    @Operation(summary = "批准写操作确认单", description = "返回 SSE 续跑流：执行已确认的写工具并流式返回最终回答")
    @PostMapping(value = "/chat/confirmations/{confirmationId}/approve",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter approveConfirmation(@PathVariable("confirmationId") String confirmationId) {
        return chatConfirmationService.approveConfirmation(confirmationId, UserContext.requireUserId(),
                TraceUtils.currentTraceIdOrEmpty());
    }

    @Operation(summary = "取消写操作确认单", description = "不执行写工具，记录取消结果")
    @PostMapping("/chat/confirmations/{confirmationId}/reject")
    public Result<Void> rejectConfirmation(@PathVariable("confirmationId") String confirmationId) {
        chatConfirmationService.rejectConfirmation(confirmationId, UserContext.requireUserId());
        return Result.ok();
    }

    @Operation(summary = "我的会话列表", description = "按最近活跃时间倒序")
    @GetMapping("/chat/sessions")
    public Result<List<SessionResponse>> listSessions() {
        return Result.ok(conversationService.listSessions(UserContext.requireUserId()));
    }

    @Operation(summary = "会话消息列表", description = "只能查自己的会话；返回用户与助手消息")
    @GetMapping("/chat/sessions/{chatId}/messages")
    public Result<List<MessageResponse>> listMessages(@PathVariable("chatId") String chatId) {
        return Result.ok(conversationService.listMessages(chatId, UserContext.requireUserId()));
    }

    @Operation(summary = "删除会话", description = "逻辑删除自己的会话")
    @DeleteMapping("/chat/sessions/{chatId}")
    public Result<Void> deleteSession(@PathVariable("chatId") String chatId) {
        conversationService.deleteSession(chatId, UserContext.requireUserId());
        return Result.ok();
    }
}
