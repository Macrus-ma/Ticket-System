package com.ticket.agent.application;

import com.ticket.agent.application.AiTraceRecorder;
import com.ticket.agent.application.CitationFormatter;
import com.ticket.agent.application.GuardrailService;
import com.ticket.agent.application.QueryRewriter;
import com.ticket.agent.application.TokenUsage;
import com.ticket.agent.domain.model.AssistantType;
import com.ticket.agent.domain.model.ChatMessage;
import com.ticket.agent.domain.model.ChatSession;
import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.domain.repository.ChatMessageRepository;
import com.ticket.agent.domain.repository.ChatSessionRepository;
import com.ticket.agent.infrastructure.tool.TicketTools;
import com.ticket.agent.application.tool.ToolAuditRecorder;
import com.ticket.agent.infrastructure.ai.AiModelRegistry;
import com.ticket.agent.infrastructure.ai.AiModelStatus;
import com.ticket.agent.infrastructure.ai.AssistantPrompts;
import com.ticket.agent.infrastructure.ai.ModelCircuitBreaker;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.mcp.McpToolCatalog;
import com.ticket.agent.infrastructure.metrics.AiMetrics;
import com.ticket.agent.infrastructure.ops.OpsTools;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import com.ticket.agent.infrastructure.rag.RagResult;
import com.ticket.agent.interfaces.dto.ChatRequest;
import com.ticket.agent.interfaces.dto.ChatSyncResponse;
import com.ticket.agent.application.ChatService;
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
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 聊天用例编排：会话/历史消息落库 → 按助手类型准备提示词与工具 → 调用模型（流式或非流式）
 * → 写回消息与调用链路。未配置模型时走明确降级：rule 返回规则原文，其他类型返回中文提示。
 * <p>
 * AI 深度包接入点（都放在编排层，不污染领域逻辑）：
 * <ul>
 *     <li>输入防护：调模型前先过 {@link GuardrailService}，命中即拒绝；</li>
 *     <li>多轮改写：规则助手检索前用 {@link QueryRewriter} 补全省略/指代问题；</li>
 *     <li>引用溯源：规则助手答案附 {@link CitationFormatter} 来源，同步接口额外返回 sources；</li>
 *     <li>熔断降级：{@link ModelCircuitBreaker} 打开时不再调模型，直接给规则原文或中文提示；</li>
 *     <li>指标：{@link AiMetrics} 上报成功/失败/拦截与 token 消耗。</li>
 * </ul>
 * 这些附加能力全部失败可降级：防护/改写/引用都是纯逻辑，指标上报内部吞异常，不影响原有聊天主链路。
 * </p>
 */
@Service
public class ChatServiceImpl implements ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatServiceImpl.class);

    private static final long SSE_TIMEOUT_MS = 180_000L;

    private static final int RULE_TOP_K = 3;

    private static final int MAX_HISTORY_LIMIT = 50;

    private static final int TITLE_MAX_LENGTH = 30;

    private static final String EMPTY_ANSWER = "（模型没有返回内容，请换个问法再试）";

    private static final String CIRCUIT_OPEN_ANSWER =
            "AI 助手暂时不可用（连续调用失败已触发熔断保护），请稍后重试；规则类问题可先查看平台官方规则说明。";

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

    private final GuardrailService guardrailService;

    private final QueryRewriter queryRewriter;

    private final ModelCircuitBreaker circuitBreaker;

    private final AiMetrics aiMetrics;

    private final ToolAuditRecorder toolAuditRecorder;

    private final ExecutorService agentChatExecutor;

    public ChatServiceImpl(ChatSessionRepository chatSessionRepository,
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
                                  GuardrailService guardrailService,
                                  QueryRewriter queryRewriter,
                                  ModelCircuitBreaker circuitBreaker,
                                  AiMetrics aiMetrics,
                                  ToolAuditRecorder toolAuditRecorder,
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
        this.guardrailService = guardrailService;
        this.queryRewriter = queryRewriter;
        this.circuitBreaker = circuitBreaker;
        this.aiMetrics = aiMetrics;
        this.toolAuditRecorder = toolAuditRecorder;
        this.agentChatExecutor = agentChatExecutor;
    }

    /**
     * SSE 流式聊天。先在当前线程完成会话准备，再把模型订阅放到独立线程池，避免占用 Web 请求线程。
     */
    @Override
    public SseEmitter streamChat(ChatRequest request, Long userId, String traceId) {
        AssistantType type = AssistantType.fromCode(request.type());
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        agentChatExecutor.execute(() -> doStreamChat(emitter, request, type, userId, traceId));
        return emitter;
    }

    /**
     * 非流式聊天，便于接口测试和失败兜底。
     */
    @Override
    public ChatSyncResponse syncChat(ChatRequest request, Long userId, String traceId) {
        long start = System.currentTimeMillis();
        AssistantType type = AssistantType.fromCode(request.type());
        String chatId = ensureSession(request.chatId(), userId, type, request.message());
        List<ChatMessage> history = chatMessageRepository.listRecent(chatId, maxHistoryMessages());
        chatMessageRepository.save(newMessage(chatId, "user", request.message(), 0));

        GuardrailService.Verdict verdict = guardrailService.inspect(request.message());
        if (verdict.blocked()) {
            return blockSyncChat(chatId, userId, traceId, type, verdict, start);
        }

        ResolvedModel resolved = resolveModel(request.model());

        List<KnowledgeChunk> citationChunks = List.of();
        String ruleContext = null;
        if (type == AssistantType.RULE) {
            RagResult ragResult = hybridRetriever.retrieve(rewriteRuleQuery(request.message(), history, chatId, traceId));
            citationChunks = ragResult.knowledgeChunks();
            if (resolved.chatClient().isEmpty()) {
                // 规则助手未配置模型时仍可离线回答：直接返回检索原文，不视为失败
                String offlineAnswer = knowledgeBase.formatOfflineAnswer(request.message(), citationChunks);
                String answer = CitationFormatter.appendSources(offlineAnswer, citationChunks);
                chatMessageRepository.save(newMessage(chatId, "assistant", answer, 0));
                aiTraceRecorder.record(traceId, chatId, userId, "rag-" + ragResult.mode().name().toLowerCase(),
                        type, TokenUsage.EMPTY, cost(start), true, "");
                aiMetrics.chatResult("success");
                return new ChatSyncResponse(chatId, answer, CitationFormatter.sources(citationChunks));
            }
            ruleContext = knowledgeBase.formatContext(citationChunks);
        }

        if (resolved.chatClient().isEmpty()) {
            aiMetrics.chatResult("fail");
            aiTraceRecorder.record(traceId, chatId, userId, aiModelStatus.getModelName(), type, TokenUsage.EMPTY,
                    cost(start), false, "AI_MODEL_NOT_CONFIGURED");
            throw new BusinessException(ResultCode.AI_MODEL_NOT_CONFIGURED, aiModelStatus.getNotConfiguredMessage());
        }
        ChatClient chatClient = resolved.chatClient().orElseThrow();

        if (!circuitBreaker.allowRequest()) {
            return degradeSyncChat(chatId, userId, traceId, type, request.message(), citationChunks, start);
        }

        ChatResponse response;
        try {
            // 模型调用是第三方远程依赖，异常类型不可枚举；这里必须兜底：
            // 把失败翻译成业务异常并计入熔断，避免单次模型故障拖垮整个聊天链路
            response = buildRequestSpec(chatClient, type, ruleContext, history, request.message(), userId, chatId).
                    call().
                    chatResponse();
        } catch (RuntimeException e) {
            circuitBreaker.recordFailure();
            aiMetrics.chatResult("fail");
            log.warn("同步调用模型失败 conversationId={} model={}", chatId, resolved.modelId(), e);
            aiTraceRecorder.record(traceId, chatId, userId, resolved.modelId(), type, TokenUsage.EMPTY,
                    cost(start), false, e.getMessage());
            throw new BusinessException(ResultCode.AI_SERVICE_UNAVAILABLE, "AI 服务调用失败，请稍后重试。");
        }
        circuitBreaker.recordSuccess();
        String answer = extractText(response);
        if (answer.isBlank()) {
            answer = EMPTY_ANSWER;
        }
        TokenUsage usage = extractUsage(response);
        String answerWithSources = CitationFormatter.appendSources(answer, citationChunks);
        chatMessageRepository.save(newMessage(chatId, "assistant", answerWithSources, usage.totalTokens()));
        aiTraceRecorder.record(traceId, chatId, userId, resolved.modelId(), type, usage,
                cost(start), true, "");
        aiMetrics.chatResult("success");
        aiMetrics.recordTokens(usage.totalTokens());
        return new ChatSyncResponse(chatId, answerWithSources, CitationFormatter.sources(citationChunks));
    }

    /**
     * 解析本次请求使用的模型：请求里显式指定的可用模型优先，否则用默认模型。
     * 没有任何可用模型时 chatClient 为空 Optional，由调用方走「未配置」降级。
     */
    private ResolvedModel resolveModel(String requestedModel) {
        String modelId = aiModelRegistry.resolve(requestedModel).orElse(aiModelStatus.getModelName());
        return new ResolvedModel(modelId, aiModelRegistry.client(modelId));
    }

    private record ResolvedModel(String modelId, Optional<ChatClient> chatClient) {
    }

    /**
     * 输入防护命中：不调模型、不把用户原文写进日志，只记录命中的规则名与链路信息。
     */
    private ChatSyncResponse blockSyncChat(String chatId, Long userId, String traceId, AssistantType type,
                                           GuardrailService.Verdict verdict, long start) {
        log.warn("命中输入防护 conversationId={} traceId={} type={} rule={}",
                chatId, traceId, type.getCode(), verdict.rule());
        aiMetrics.chatResult("blocked");
        chatMessageRepository.save(newMessage(chatId, "assistant", verdict.safeReply(), 0));
        aiTraceRecorder.record(traceId, chatId, userId, "guardrail", type, TokenUsage.EMPTY, cost(start), false,
                "GUARDRAIL_BLOCKED:" + verdict.rule());
        return new ChatSyncResponse(chatId, verdict.safeReply(), List.of());
    }

    /**
     * 熔断打开：不再发起模型调用。规则助手仍能返回离线规则原文（附来源），其他助手给统一中文提示。
     */
    private ChatSyncResponse degradeSyncChat(String chatId, Long userId, String traceId, AssistantType type,
                                             String originalMessage, List<KnowledgeChunk> citationChunks, long start) {
        String answer;
        if (type == AssistantType.RULE) {
            answer = CitationFormatter.appendSources(
                    knowledgeBase.formatOfflineAnswer(originalMessage, citationChunks), citationChunks);
        } else {
            answer = CIRCUIT_OPEN_ANSWER;
        }
        chatMessageRepository.save(newMessage(chatId, "assistant", answer, 0));
        aiTraceRecorder.record(traceId, chatId, userId, "circuit-open", type, TokenUsage.EMPTY, cost(start), false,
                "CIRCUIT_OPEN");
        aiMetrics.chatResult("fail");
        log.warn("模型熔断打开，返回降级回答 conversationId={} type={}", chatId, type.getCode());
        return new ChatSyncResponse(chatId, answer, CitationFormatter.sources(citationChunks));
    }

    private void doStreamChat(SseEmitter emitter, ChatRequest request, AssistantType type, Long userId,
                              String traceId) {
        long start = System.currentTimeMillis();
        try {
            final String chatId = ensureSession(request.chatId(), userId, type, request.message());
            final List<ChatMessage> history = chatMessageRepository.listRecent(chatId, maxHistoryMessages());
            chatMessageRepository.save(newMessage(chatId, "user", request.message(), 0));

            GuardrailService.Verdict verdict = guardrailService.inspect(request.message());
            if (verdict.blocked()) {
                blockStreamChat(emitter, chatId, userId, traceId, type, verdict, start);
                return;
            }

            final ResolvedModel resolved = resolveModel(request.model());

            List<KnowledgeChunk> chunks = List.of();
            String ruleContext = null;
            if (type == AssistantType.RULE) {
                RagResult ragResult = hybridRetriever.retrieve(rewriteRuleQuery(request.message(), history, chatId, traceId));
                chunks = ragResult.knowledgeChunks();
                if (resolved.chatClient().isEmpty()) {
                    // 规则助手未配置模型时仍可离线回答：直接返回检索原文，不视为失败
                    String offlineAnswer = knowledgeBase.formatOfflineAnswer(request.message(), chunks);
                    chatMessageRepository.save(newMessage(chatId, "assistant",
                            CitationFormatter.appendSources(offlineAnswer, chunks), 0));
                    aiTraceRecorder.record(traceId, chatId, userId, "rag-" + ragResult.mode().name().toLowerCase(),
                            type, TokenUsage.EMPTY, cost(start), true, "");
                    aiMetrics.chatResult("success");
                    sendMessage(emitter, offlineAnswer);
                    sendCitation(emitter, chunks);
                    sendDone(emitter, chatId);
                    return;
                }
                ruleContext = knowledgeBase.formatContext(chunks);
            }
            final List<KnowledgeChunk> citationChunks = chunks;

            if (resolved.chatClient().isEmpty()) {
                String message = aiModelStatus.getNotConfiguredMessage();
                chatMessageRepository.save(newMessage(chatId, "assistant", message, 0));
                aiTraceRecorder.record(traceId, chatId, userId, aiModelStatus.getModelName(), type,
                        TokenUsage.EMPTY, cost(start), false, "AI_MODEL_NOT_CONFIGURED");
                aiMetrics.chatResult("fail");
                sendMessage(emitter, message);
                sendDone(emitter, chatId);
                return;
            }
            ChatClient chatClient = resolved.chatClient().orElseThrow();

            if (!circuitBreaker.allowRequest()) {
                degradeStreamChat(emitter, chatId, userId, traceId, type, request.message(), citationChunks, start);
                return;
            }

            final StringBuilder answer = new StringBuilder();
            final AtomicReference<ChatResponse> lastResponse = new AtomicReference<>();
            buildRequestSpec(chatClient, type, ruleContext, history, request.message(), userId, chatId).
                    stream().
                    chatResponse().
                    subscribe(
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
                                    start, answer.toString(), lastResponse.get(), citationChunks));
        } catch (BusinessException e) {
            // 会话校验等业务失败：把可展示的中文提示原样推给客户端，不计入模型熔断
            aiMetrics.chatResult("fail");
            log.warn("流式聊天业务校验失败 userId={} traceId={}", userId, traceId, e);
            sendMessage(emitter, e.getMessage());
            sendDone(emitter, "");
        } catch (RuntimeException e) {
            // 这里是建会话/落库/检索等非模型异常：只记请求失败指标，不计入模型熔断，
            // 否则数据库抖动会把模型熔断误打开
            aiMetrics.chatResult("fail");
            log.error("流式聊天处理失败 userId={} traceId={}", userId, traceId, e);
            sendMessage(emitter, "AI 助手处理失败，请稍后重试。");
            sendDone(emitter, "");
        }
    }

    private void blockStreamChat(SseEmitter emitter, String chatId, Long userId, String traceId,
                                 AssistantType type, GuardrailService.Verdict verdict, long start) {
        log.warn("命中输入防护 conversationId={} traceId={} type={} rule={}",
                chatId, traceId, type.getCode(), verdict.rule());
        aiMetrics.chatResult("blocked");
        try {
            chatMessageRepository.save(newMessage(chatId, "assistant", verdict.safeReply(), 0));
            aiTraceRecorder.record(traceId, chatId, userId, "guardrail", type, TokenUsage.EMPTY, cost(start), false,
                    "GUARDRAIL_BLOCKED:" + verdict.rule());
        } catch (RuntimeException e) {
            // 防护命中的安全提示必须送达用户，审计落库失败不能阻断推送
            log.warn("防护拦截结果落库失败 conversationId={}", chatId, e);
        }
        sendMessage(emitter, verdict.safeReply());
        sendDone(emitter, chatId);
    }

    private void degradeStreamChat(SseEmitter emitter, String chatId, Long userId, String traceId,
                                   AssistantType type, String originalMessage,
                                   List<KnowledgeChunk> citationChunks, long start) {
        boolean rule = type == AssistantType.RULE;
        String offlineAnswer = rule ? knowledgeBase.formatOfflineAnswer(originalMessage, citationChunks) : CIRCUIT_OPEN_ANSWER;
        String answer = rule ? CitationFormatter.appendSources(offlineAnswer, citationChunks) : offlineAnswer;
        aiMetrics.chatResult("fail");
        try {
            chatMessageRepository.save(newMessage(chatId, "assistant", answer, 0));
            aiTraceRecorder.record(traceId, chatId, userId, "circuit-open", type, TokenUsage.EMPTY, cost(start), false,
                    "CIRCUIT_OPEN");
        } catch (RuntimeException e) {
            // 熔断降级回答必须照常推送，落库失败只记日志，不能让客户端一直等待
            log.warn("熔断降级回答落库失败 conversationId={}", chatId, e);
        }
        log.warn("模型熔断打开，返回降级回答 conversationId={} type={}", chatId, type.getCode());
        sendMessage(emitter, offlineAnswer);
        sendCitation(emitter, citationChunks);
        sendDone(emitter, chatId);
    }

    private void handleStreamComplete(SseEmitter emitter, String chatId, Long userId, String traceId,
                                      AssistantType type, String modelId, long start, String answerText,
                                      ChatResponse lastResponse, List<KnowledgeChunk> citationChunks) {
        try {
            circuitBreaker.recordSuccess();
            TokenUsage usage = extractUsage(lastResponse);
            String answer = answerText.isBlank() ? EMPTY_ANSWER : answerText;
            String answerWithSources = CitationFormatter.appendSources(answer, citationChunks);
            chatMessageRepository.save(newMessage(chatId, "assistant", answerWithSources, usage.totalTokens()));
            aiTraceRecorder.record(traceId, chatId, userId, modelId, type, usage, cost(start), true, "");
            aiMetrics.chatResult("success");
            aiMetrics.recordTokens(usage.totalTokens());
            // 流式协议不变：来源作为最后一条普通 message 事件追加，前端无需改动
            sendCitation(emitter, citationChunks);
        } catch (RuntimeException e) {
            // 完成事件必须照常发出：落库失败只记日志，否则前端会一直等待 done 而超时
            log.warn("流式回答落库失败 conversationId={}", chatId, e);
        }
        sendDone(emitter, chatId);
    }

    private void handleStreamError(SseEmitter emitter, String chatId, Long userId, String traceId,
                                   AssistantType type, String modelId, long start, Throwable error) {
        circuitBreaker.recordFailure();
        aiMetrics.chatResult("fail");
        log.warn("流式调用模型失败 conversationId={} model={}", chatId, modelId, error);
        String friendly = "AI 服务调用失败，请稍后重试。";
        try {
            chatMessageRepository.save(newMessage(chatId, "assistant", friendly, 0));
        } catch (RuntimeException e) {
            // 失败提示必须送达用户，落库失败只记日志，不能阻断推送
            log.warn("失败消息落库失败 conversationId={}", chatId, e);
        }
        aiTraceRecorder.record(traceId, chatId, userId, modelId, type, TokenUsage.EMPTY,
                cost(start), false, error == null ? "unknown" : error.getMessage());
        sendMessage(emitter, friendly);
        sendDone(emitter, chatId);
    }

    /**
     * 规则助手检索前做多轮改写。原问题与改写结果只写日志（含 PII 脱敏），
     * 不改 d_ai_trace 表结构，避免为一条调试信息引入数据库迁移。
     */
    private String rewriteRuleQuery(String message, List<ChatMessage> history, String chatId, String traceId) {
        String rewritten = queryRewriter.rewrite(message, history);
        if (!rewritten.equals(message)) {
            log.info("规则助手查询改写 conversationId={} traceId={} original={} rewritten={}",
                    chatId, traceId, guardrailService.maskPii(message), guardrailService.maskPii(rewritten));
        }
        return rewritten;
    }

    /**
     * 三类助手共用的请求构建：system 提示词不同，assistant 挂业务工具、ops 挂运维工具、rule 不挂工具。
     * 调用方已保证 chatClient 非空（未配置模型时提前降级），这里不再重复判空。
     */
    private ChatClient.ChatClientRequestSpec buildRequestSpec(ChatClient chatClient, AssistantType type,
                                                              String ruleContext, List<ChatMessage> history,
                                                              String message, Long userId, String chatId) {
        ChatClient.ChatClientRequestSpec spec = chatClient.prompt().
                system(AssistantPrompts.systemPrompt(type, ruleContext)).
                messages(toSpringAiMessages(history)).
                user(message);
        if (type == AssistantType.ASSISTANT) {
            // 工具实例按请求创建，把 userId/chatId 固化进去，避免异步线程丢失 UserContext
            spec = spec.tools(new TicketTools(programClient, orderClient, userClient, userId, chatId,
                    toolAuditRecorder));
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
        if (StringUtils.hasText(requestedChatId)) {
            // 一条 Optional 链同时表达「会话存在」与「归属当前用户」，避免先判空再判归属的长链
            return chatSessionRepository.findByChatId(requestedChatId.trim()).
                    filter(session -> session.userId().equals(userId)).
                    orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "会话不存在或不属于当前用户")).
                    chatId();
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
        String title = Objects.toString(message, "").replaceAll("\\s+", " ").trim();
        return title.length() <= TITLE_MAX_LENGTH ? title : title.substring(0, TITLE_MAX_LENGTH);
    }

    private int maxHistoryMessages() {
        return Math.max(0, Math.min(agentAiProperties.getMaxHistoryMessages(), MAX_HISTORY_LIMIT));
    }

    private String extractText(ChatResponse response) {
        return Optional.ofNullable(response).
                map(ChatResponse::getResult).
                map(Generation::getOutput).
                map(AssistantMessage::getText).
                orElse("");
    }

    private boolean hasUsage(ChatResponse response) {
        return Optional.ofNullable(response).
                map(ChatResponse::getMetadata).
                map(metadata -> metadata.getUsage()).
                isPresent();
    }

    private TokenUsage extractUsage(ChatResponse response) {
        if (!hasUsage(response)) {
            return TokenUsage.EMPTY;
        }
        Usage usage = response.getMetadata().getUsage();
        int promptTokens = Objects.requireNonNullElse(usage.getPromptTokens(), 0);
        int completionTokens = Objects.requireNonNullElse(usage.getCompletionTokens(), 0);
        int totalTokens = Objects.requireNonNullElseGet(usage.getTotalTokens(), () -> promptTokens + completionTokens);
        return new TokenUsage(promptTokens, completionTokens, totalTokens);
    }

    private long cost(long start) {
        return System.currentTimeMillis() - start;
    }

    /** 引用来源作为独立 message 事件追加，保持原 SSE 事件名与顺序协议不变 */
    private void sendCitation(SseEmitter emitter, List<KnowledgeChunk> chunks) {
        String citationBlock = CitationFormatter.citationBlock(chunks);
        if (!citationBlock.isEmpty()) {
            sendMessage(emitter, citationBlock);
        }
    }

    private void sendMessage(SseEmitter emitter, String text) {
        try {
            emitter.send(SseEmitter.event().name("message").data(text));
        } catch (IOException | IllegalStateException e) {
            // 客户端断开或超时后推送会失败（IOException/IllegalStateException），忽略即可，模型输出仍会正常落库
            log.debug("SSE 推送失败，客户端可能已断开");
        }
    }

    private void sendDone(SseEmitter emitter, String chatId) {
        try {
            emitter.send(SseEmitter.event().name("done").data(Map.of("chatId", chatId == null ? "" : chatId)));
        } catch (IOException | IllegalStateException e) {
            // 客户端断开或超时后推送会失败，忽略即可；done 事件是流式协议终点，仍要尝试补发 complete
            log.debug("SSE 结束事件发送失败，客户端可能已断开");
        } finally {
            emitter.complete();
        }
    }
}
