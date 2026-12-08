package com.ticket.agent.application;

import com.ticket.agent.domain.model.AssistantType;
import com.ticket.agent.domain.model.ChatMessage;
import com.ticket.agent.domain.model.ChatSession;
import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.domain.repository.ChatMessageRepository;
import com.ticket.agent.domain.repository.ChatSessionRepository;
import com.ticket.agent.domain.tool.TicketTools;
import com.ticket.agent.infrastructure.ai.AiModelRegistry;
import com.ticket.agent.infrastructure.ai.AiModelStatus;
import com.ticket.agent.infrastructure.ai.AssistantPrompts;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.mcp.McpToolCatalog;
import com.ticket.agent.infrastructure.ops.OpsTools;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import com.ticket.agent.infrastructure.rag.RagResult;
import com.ticket.agent.interfaces.dto.ChatRequest;
import com.ticket.agent.interfaces.dto.ChatSyncResponse;
import com.ticket.api.order.client.OrderClient;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.user.client.UserClient;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 聊天用例编排：会话/历史消息落库 → 按助手类型准备提示词与工具 → 调用模型（流式或非流式）
 * → 写回消息与调用链路。未配置模型时走明确降级：rule 返回规则原文，其他类型返回中文提示。
 */
@Service
public class ChatApplicationService {

    private static final Logger log = LoggerFactory.getLogger(ChatApplicationService.class);

    private static final long SSE_TIMEOUT_MS = 180_000L;

    private static final int RULE_TOP_K = 3;

    private static final int MAX_HISTORY_LIMIT = 50;

    private static final int TITLE_MAX_LENGTH = 30;

    private final ChatSessionRepository chatSessionRepository;

    private final ChatMessageRepository chatMessageRepository;

    private final KnowledgeBase knowledgeBase;

    private final HybridRetriever hybridRetriever;

    private final AiModelStatus aiModelStatus;

    private final AiModelRegistry aiModelRegistry;

    private final AgentAiProperties agentAiProperties;

    private final AiTraceRecorder aiTraceRecorder;

    private final ProgramClient programClient;

    private final OrderClient orderClient;

    private final UserClient userClient;

    private final OpsTools opsTools;

    private final McpToolCatalog mcpToolCatalog;

    private final ExecutorService agentChatExecutor;

    public ChatApplicationService(ChatSessionRepository chatSessionRepository,
                                  ChatMessageRepository chatMessageRepository,
                                  KnowledgeBase knowledgeBase,
                                  HybridRetriever hybridRetriever,
                                  AiModelStatus aiModelStatus,
                                  AiModelRegistry aiModelRegistry,
                                  AgentAiProperties agentAiProperties,
                                  AiTraceRecorder aiTraceRecorder,
                                  ProgramClient programClient,
                                  OrderClient orderClient,
                                  UserClient userClient,
                                  OpsTools opsTools,
                                  McpToolCatalog mcpToolCatalog,
                                  @Qualifier("agentChatExecutor") ExecutorService agentChatExecutor) {
        this.chatSessionRepository = chatSessionRepository;
        this.chatMessageRepository = chatMessageRepository;
        this.knowledgeBase = knowledgeBase;
        this.hybridRetriever = hybridRetriever;
        this.aiModelStatus = aiModelStatus;
        this.aiModelRegistry = aiModelRegistry;
        this.agentAiProperties = agentAiProperties;
        this.aiTraceRecorder = aiTraceRecorder;
        this.programClient = programClient;
        this.orderClient = orderClient;
        this.userClient = userClient;
        this.opsTools = opsTools;
        this.mcpToolCatalog = mcpToolCatalog;
        this.agentChatExecutor = agentChatExecutor;
    }

    /**
     * SSE 流式聊天。先在当前线程完成会话准备，再把模型订阅放到独立线程池，避免占用 Web 请求线程。
     */
    public SseEmitter streamChat(ChatRequest request, Long userId, String traceId) {
        AssistantType type = AssistantType.fromCode(request.type());
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        agentChatExecutor.execute(() -> doStreamChat(emitter, request, type, userId, traceId));
        return emitter;
    }

    /**
     * 非流式聊天，便于接口测试和失败兜底。
     */
    public ChatSyncResponse syncChat(ChatRequest request, Long userId, String traceId) {
        long start = System.currentTimeMillis();
        AssistantType type = AssistantType.fromCode(request.type());
        String chatId = ensureSession(request.chatId(), userId, type, request.message());
        List<ChatMessage> history = chatMessageRepository.listRecent(chatId, maxHistoryMessages());
        chatMessageRepository.save(newMessage(chatId, "user", request.message(), 0));

        ResolvedModel resolved = resolveModel(request.model());
        ChatClient chatClient = resolved.chatClient();

        String ruleContext = null;
        if (type == AssistantType.RULE) {
            RagResult ragResult = hybridRetriever.retrieve(request.message());
            List<KnowledgeChunk> chunks = ragResult.knowledgeChunks();
            if (chatClient == null) {
                String offlineAnswer = knowledgeBase.formatOfflineAnswer(request.message(), chunks);
                chatMessageRepository.save(newMessage(chatId, "assistant", offlineAnswer, 0));
                aiTraceRecorder.record(traceId, chatId, userId, "rag-" + ragResult.mode().name().toLowerCase(),
                        type, TokenUsage.EMPTY, System.currentTimeMillis() - start, true, "");
                return new ChatSyncResponse(chatId, offlineAnswer);
            }
            ruleContext = knowledgeBase.formatContext(chunks);
        }

        if (chatClient == null) {
            aiTraceRecorder.record(traceId, chatId, userId, aiModelStatus.getModelName(), type, TokenUsage.EMPTY,
                    System.currentTimeMillis() - start, false, "AI_MODEL_NOT_CONFIGURED");
            throw new BusinessException(ResultCode.AI_MODEL_NOT_CONFIGURED, aiModelStatus.getNotConfiguredMessage());
        }

        try {
            ChatResponse response = buildRequestSpec(chatClient, type, ruleContext, history, request.message(), userId, chatId)
                    .call()
                    .chatResponse();
            String answer = extractText(response);
            if (answer.isBlank()) {
                answer = "（模型没有返回内容，请换个问法再试）";
            }
            TokenUsage usage = extractUsage(response);
            chatMessageRepository.save(newMessage(chatId, "assistant", answer, usage.totalTokens()));
            aiTraceRecorder.record(traceId, chatId, userId, resolved.modelId(), type, usage,
                    System.currentTimeMillis() - start, true, "");
            return new ChatSyncResponse(chatId, answer);
        } catch (Exception e) {
            log.warn("同步调用模型失败 conversationId={} model={}", chatId, resolved.modelId(), e);
            aiTraceRecorder.record(traceId, chatId, userId, resolved.modelId(), type, TokenUsage.EMPTY,
                    System.currentTimeMillis() - start, false, e.getMessage());
            throw new BusinessException(ResultCode.AI_SERVICE_UNAVAILABLE, "AI 服务调用失败，请稍后重试。");
        }
    }

    /**
     * 解析本次请求使用的模型：请求里显式指定的可用模型优先，否则用默认模型。
     * 没有任何可用模型时 chatClient 为 null，由调用方走「未配置」降级。
     */
    private ResolvedModel resolveModel(String requestedModel) {
        String modelId = aiModelRegistry.resolve(requestedModel);
        if (modelId == null) {
            return new ResolvedModel(aiModelStatus.getModelName(), null);
        }
        return new ResolvedModel(modelId, aiModelRegistry.clientOrNull(modelId));
    }

    private record ResolvedModel(String modelId, ChatClient chatClient) {
    }

    private void doStreamChat(SseEmitter emitter, ChatRequest request, AssistantType type, Long userId,
                              String traceId) {
        long start = System.currentTimeMillis();
        try {
            final String chatId = ensureSession(request.chatId(), userId, type, request.message());
            final List<ChatMessage> history = chatMessageRepository.listRecent(chatId, maxHistoryMessages());
            chatMessageRepository.save(newMessage(chatId, "user", request.message(), 0));

            final ResolvedModel resolved = resolveModel(request.model());
            ChatClient chatClient = resolved.chatClient();

            String ruleContext = null;
            if (type == AssistantType.RULE) {
                RagResult ragResult = hybridRetriever.retrieve(request.message());
                List<KnowledgeChunk> chunks = ragResult.knowledgeChunks();
                if (chatClient == null) {
                    String offlineAnswer = knowledgeBase.formatOfflineAnswer(request.message(), chunks);
                    chatMessageRepository.save(newMessage(chatId, "assistant", offlineAnswer, 0));
                    aiTraceRecorder.record(traceId, chatId, userId, "rag-" + ragResult.mode().name().toLowerCase(),
                            type, TokenUsage.EMPTY, System.currentTimeMillis() - start, true, "");
                    sendMessage(emitter, offlineAnswer);
                    sendDone(emitter, chatId);
                    return;
                }
                ruleContext = knowledgeBase.formatContext(chunks);
            }

            if (chatClient == null) {
                String message = aiModelStatus.getNotConfiguredMessage();
                chatMessageRepository.save(newMessage(chatId, "assistant", message, 0));
                aiTraceRecorder.record(traceId, chatId, userId, aiModelStatus.getModelName(), type,
                        TokenUsage.EMPTY, System.currentTimeMillis() - start, false, "AI_MODEL_NOT_CONFIGURED");
                sendMessage(emitter, message);
                sendDone(emitter, chatId);
                return;
            }

            final StringBuilder answer = new StringBuilder();
            final AtomicReference<ChatResponse> lastResponse = new AtomicReference<>();
            buildRequestSpec(chatClient, type, ruleContext, history, request.message(), userId, chatId)
                    .stream()
                    .chatResponse()
                    .subscribe(
                            chunk -> {
                                String text = extractText(chunk);
                                if (!text.isEmpty()) {
                                    answer.append(text);
                                    sendMessage(emitter, text);
                                }
                                if (hasUsage(chunk)) {
                                    lastResponse.set(chunk);
                                }
                            },
                            error -> handleStreamError(emitter, chatId, userId, traceId, type, resolved.modelId(),
                                    start, error),
                            () -> handleStreamComplete(emitter, chatId, userId, traceId, type, resolved.modelId(),
                                    start, answer.toString(), lastResponse.get()));
        } catch (Exception e) {
            log.error("流式聊天处理失败 userId={} traceId={}", userId, traceId, e);
            sendMessage(emitter, "AI 助手处理失败，请稍后重试。");
            sendDone(emitter, "");
        }
    }

    private void handleStreamComplete(SseEmitter emitter, String chatId, Long userId, String traceId,
                                      AssistantType type, String modelId, long start, String answerText,
                                      ChatResponse lastResponse) {
        try {
            TokenUsage usage = extractUsage(lastResponse);
            String answer = answerText.isBlank() ? "（模型没有返回内容，请换个问法再试）" : answerText;
            chatMessageRepository.save(newMessage(chatId, "assistant", answer, usage.totalTokens()));
            aiTraceRecorder.record(traceId, chatId, userId, modelId, type, usage,
                    System.currentTimeMillis() - start, true, "");
        } catch (Exception e) {
            log.warn("流式回答落库失败 conversationId={}", chatId, e);
        }
        sendDone(emitter, chatId);
    }

    private void handleStreamError(SseEmitter emitter, String chatId, Long userId, String traceId,
                                   AssistantType type, String modelId, long start, Throwable error) {
        log.warn("流式调用模型失败 conversationId={} model={}", chatId, modelId, error);
        String friendly = "AI 服务调用失败，请稍后重试。";
        try {
            chatMessageRepository.save(newMessage(chatId, "assistant", friendly, 0));
        } catch (Exception e) {
            log.warn("失败消息落库失败 conversationId={}", chatId, e);
        }
        aiTraceRecorder.record(traceId, chatId, userId, modelId, type, TokenUsage.EMPTY,
                System.currentTimeMillis() - start, false, error == null ? "unknown" : error.getMessage());
        sendMessage(emitter, friendly);
        sendDone(emitter, chatId);
    }

    /**
     * 三类助手共用的请求构建：system 提示词不同，assistant 挂业务工具、ops 挂运维工具、rule 不挂工具。
     */
    private ChatClient.ChatClientRequestSpec buildRequestSpec(ChatClient chatClient, AssistantType type,
                                                              String ruleContext, List<ChatMessage> history,
                                                              String message, Long userId, String chatId) {
        if (chatClient == null) {
            throw new BusinessException(ResultCode.AI_MODEL_NOT_CONFIGURED, aiModelStatus.getNotConfiguredMessage());
        }
        ChatClient.ChatClientRequestSpec spec = chatClient.prompt()
                .system(AssistantPrompts.systemPrompt(type, ruleContext))
                .messages(toSpringAiMessages(history))
                .user(message);
        if (type == AssistantType.ASSISTANT) {
            // 工具实例按请求创建，把 userId/chatId 固化进去，避免异步线程丢失 UserContext
            spec = spec.tools(new TicketTools(programClient, orderClient, userClient, userId, chatId));
        } else if (type == AssistantType.OPS) {
            // 运维助手同时挂本地工具与 MCP 工具：MCP Server 不可用时目录返回空数组，自动降级为本地工具
            spec = spec.tools(opsTools);
            ToolCallback[] mcpTools = mcpToolCatalog.toolCallbacks();
            if (mcpTools.length > 0) {
                spec = spec.tools((Object[]) mcpTools);
            }
        }
        return spec;
    }

    private List<Message> toSpringAiMessages(List<ChatMessage> history) {
        List<Message> messages = new ArrayList<>(history.size());
        for (ChatMessage message : history) {
            if ("user".equals(message.role())) {
                messages.add(new UserMessage(message.content()));
            } else if ("assistant".equals(message.role())) {
                messages.add(new AssistantMessage(message.content()));
            }
        }
        return messages;
    }

    private String ensureSession(String requestedChatId, Long userId, AssistantType type, String message) {
        if (requestedChatId != null && !requestedChatId.isBlank()) {
            ChatSession session = chatSessionRepository.findByChatId(requestedChatId.trim());
            if (session == null || !session.userId().equals(userId)) {
                throw new BusinessException(ResultCode.NOT_FOUND, "会话不存在或不属于当前用户");
            }
            return session.chatId();
        }
        String chatId = UUID.randomUUID().toString().replace("-", "");
        ChatSession session = new ChatSession(SnowflakeIdGenerator.getInstance().nextId(), chatId, userId,
                type.getCode(), buildTitle(message), null, null);
        chatSessionRepository.save(session);
        return chatId;
    }

    private ChatMessage newMessage(String chatId, String role, String content, int tokenCount) {
        return new ChatMessage(SnowflakeIdGenerator.getInstance().nextId(), chatId, role, content, tokenCount, null);
    }

    private String buildTitle(String message) {
        String title = message == null ? "" : message.replaceAll("\\s+", " ").trim();
        return title.length() <= TITLE_MAX_LENGTH ? title : title.substring(0, TITLE_MAX_LENGTH);
    }

    private int maxHistoryMessages() {
        return Math.max(0, Math.min(agentAiProperties.getMaxHistoryMessages(), MAX_HISTORY_LIMIT));
    }

    private String extractText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return "";
        }
        String text = response.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    private boolean hasUsage(ChatResponse response) {
        return response != null && response.getMetadata() != null && response.getMetadata().getUsage() != null;
    }

    private TokenUsage extractUsage(ChatResponse response) {
        if (!hasUsage(response)) {
            return TokenUsage.EMPTY;
        }
        Usage usage = response.getMetadata().getUsage();
        int promptTokens = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        int completionTokens = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        int totalTokens = usage.getTotalTokens() == null ? promptTokens + completionTokens : usage.getTotalTokens();
        return new TokenUsage(promptTokens, completionTokens, totalTokens);
    }

    private void sendMessage(SseEmitter emitter, String text) {
        try {
            emitter.send(SseEmitter.event().name("message").data(text));
        } catch (Exception e) {
            // 客户端断开后继续推送会抛异常，此时忽略即可，模型输出仍会正常落库
            log.debug("SSE 推送失败，客户端可能已断开");
        }
    }

    private void sendDone(SseEmitter emitter, String chatId) {
        try {
            emitter.send(SseEmitter.event().name("done").data(Map.of("chatId", chatId == null ? "" : chatId)));
            emitter.complete();
        } catch (Exception e) {
            log.debug("SSE 结束事件发送失败，客户端可能已断开");
            emitter.complete();
        }
    }
}
