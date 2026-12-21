package com.ticket.agent.service.impl;

import com.ticket.agent.ai.AiCallContext;
import com.ticket.agent.ai.AiModelRegistry;
import com.ticket.agent.ai.AiModelStatus;
import com.ticket.agent.ai.AssistantPrompts;
import com.ticket.agent.ai.ModelCircuitBreaker;
import com.ticket.agent.ai.ModelCircuitBreakerRegistry;
import com.ticket.agent.ai.ModelErrorClassifier;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.confirmation.ConfirmationItem;
import com.ticket.agent.confirmation.ConfirmationMessage;
import com.ticket.agent.confirmation.ConfirmationRecord;
import com.ticket.agent.confirmation.ConfirmationStore;
import com.ticket.agent.confirmation.ConfirmationToolCall;
import com.ticket.agent.confirmation.ConfirmationUnavailableException;
import com.ticket.agent.dto.ChatRequest;
import com.ticket.agent.dto.TokenUsage;
import com.ticket.agent.entity.ChatMessage;
import com.ticket.agent.entity.ChatSession;
import com.ticket.agent.entity.KnowledgeChunk;
import com.ticket.agent.enums.AssistantType;
import com.ticket.agent.guard.AnswerJudgeService;
import com.ticket.agent.guard.EvidenceGate;
import com.ticket.agent.guard.JudgeOutcome;
import com.ticket.agent.guard.JudgeVerdict;
import com.ticket.agent.metrics.AiMetrics;
import com.ticket.agent.pii.PiiMaskingContext;
import com.ticket.agent.pii.PiiMaskingException;
import com.ticket.agent.rag.HybridRetriever;
import com.ticket.agent.rag.KnowledgeBase;
import com.ticket.agent.rag.KnowledgeVersionManager;
import com.ticket.agent.rag.RagResult;
import com.ticket.agent.repository.ChatMessageRepository;
import com.ticket.agent.repository.ChatSessionRepository;
import com.ticket.agent.service.ChatService;
import com.ticket.agent.service.UserPreferenceService;
import com.ticket.agent.tool.ToolAuditRecorder;
import com.ticket.agent.vo.ChatSyncResponse;
import com.ticket.agent.vo.PreferenceResponse;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * 聊天用例编排：会话/历史消息落库 → 按助手类型准备提示词与工具 → 调用模型（流式或非流式）
 * → 写回消息与调用链路。未配置模型时走明确降级：rule 返回规则原文，其他类型返回中文提示。
 * <p>
 * 本类承载 AI 生产化能力（都放在编排层，不污染领域逻辑）：
 * <ul>
 *     <li>输入与输出 PII 脱敏/还原，fail-closed；</li>
 *     <li>模型级熔断 + 按配置顺序 fallback，只在首包前、无可重试工具副作用时切换；</li>
 *     <li>工具轮次上限与每轮轨迹（轮次顾问 + 工具管理器）；</li>
 *     <li>写操作两步确认：模型要求确认时暂停，确认单存 Redis，用户在聊天卡片确认后续跑；</li>
 *     <li>指标与 d_ai_trace 记录。</li>
 * </ul>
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

    private static final String PII_FAILED_MESSAGE = "隐私保护处理失败，已取消本次模型调用，请稍后重试。";

    private static final String CONFIRMATION_EXPIRED_MESSAGE = "确认单不存在、已过期或已被处理，请重新发起操作。";

    private static final String CONFIRMATION_PREVIEW_FAILED = "无法发起操作确认：%s。请补充或修正信息后重试。";

    private static final String RATE_LIMITED_MESSAGE = "AI 请求过于频繁，请稍后再试。";

    private final ChatSessionRepository chatSessionRepository;

    private final ChatMessageRepository chatMessageRepository;

    private final KnowledgeBase knowledgeBase;

    private final HybridRetriever hybridRetriever;

    private final AiModelStatus aiModelStatus;

    private final AiModelRegistry aiModelRegistry;

    private final AgentAiProperties agentAiProperties;

    private final AiTraceRecorder aiTraceRecorder;

    private final GuardrailService guardrailService;

    private final QueryRewriter queryRewriter;

    private final ModelCircuitBreakerRegistry modelCircuitBreakerRegistry;

    private final AiMetrics aiMetrics;

    private final ChatToolFactory chatToolFactory;

    private final ChatConfirmationService chatConfirmationService;

    private final ChatEventSender chatEventSender;

    private final ToolAuditRecorder toolAuditRecorder;

    private final ExecutorService agentChatExecutor;

    private final ToolCallingManager toolCallingManager;

    private final ConfirmationStore confirmationStore;

    private final EvidenceGate evidenceGate;

    private final AnswerJudgeService answerJudgeService;

    private final AiBudgetService aiBudgetService;

    private final AiRateLimitService aiRateLimitService;

    private final AnswerCacheService answerCacheService;

    private final KnowledgeVersionManager knowledgeVersionManager;

    private final UserPreferenceService userPreferenceService;

    private final SessionSummaryService sessionSummaryService;

    public ChatServiceImpl(ChatSessionRepository chatSessionRepository,
                           ChatMessageRepository chatMessageRepository,
                           KnowledgeBase knowledgeBase,
                           HybridRetriever hybridRetriever,
                           AiModelStatus aiModelStatus,
                           AiModelRegistry aiModelRegistry,
                           AgentAiProperties agentAiProperties,
                           AiTraceRecorder aiTraceRecorder,
                           GuardrailService guardrailService,
                           QueryRewriter queryRewriter,
                           ModelCircuitBreakerRegistry modelCircuitBreakerRegistry,
                           AiMetrics aiMetrics,
                           ChatToolFactory chatToolFactory,
                           ChatConfirmationService chatConfirmationService,
                           ChatEventSender chatEventSender,
                           ToolAuditRecorder toolAuditRecorder,
                           @Qualifier("agentChatExecutor") ExecutorService agentChatExecutor,
                           ToolCallingManager toolCallingManager,
                           ConfirmationStore confirmationStore,
                           EvidenceGate evidenceGate,
                           AnswerJudgeService answerJudgeService,
                           AiBudgetService aiBudgetService,
                           AiRateLimitService aiRateLimitService,
                           AnswerCacheService answerCacheService,
                           KnowledgeVersionManager knowledgeVersionManager,
                           UserPreferenceService userPreferenceService,
                           SessionSummaryService sessionSummaryService) {
        this.chatSessionRepository = chatSessionRepository;
        this.chatMessageRepository = chatMessageRepository;
        this.knowledgeBase = knowledgeBase;
        this.hybridRetriever = hybridRetriever;
        this.aiModelStatus = aiModelStatus;
        this.aiModelRegistry = aiModelRegistry;
        this.agentAiProperties = agentAiProperties;
        this.aiTraceRecorder = aiTraceRecorder;
        this.guardrailService = guardrailService;
        this.queryRewriter = queryRewriter;
        this.modelCircuitBreakerRegistry = modelCircuitBreakerRegistry;
        this.aiMetrics = aiMetrics;
        this.chatToolFactory = chatToolFactory;
        this.chatConfirmationService = chatConfirmationService;
        this.chatEventSender = chatEventSender;
        this.toolAuditRecorder = toolAuditRecorder;
        this.agentChatExecutor = agentChatExecutor;
        this.toolCallingManager = toolCallingManager;
        this.confirmationStore = confirmationStore;
        this.evidenceGate = evidenceGate;
        this.answerJudgeService = answerJudgeService;
        this.aiBudgetService = aiBudgetService;
        this.aiRateLimitService = aiRateLimitService;
        this.answerCacheService = answerCacheService;
        this.knowledgeVersionManager = knowledgeVersionManager;
        this.userPreferenceService = userPreferenceService;
        this.sessionSummaryService = sessionSummaryService;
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
     * 非流式聊天，便于接口测试和失败兜底。同步接口没有 SSE 确认通道，遇到需要确认的写工具只拒绝执行并提示。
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
        if (!aiRateLimitService.tryAcquire(userId)) {
            return rateLimitedSync(chatId, userId, traceId, type, start);
        }

        ResolvedModel resolved = resolveModel(request.model(), type.getCode());
        List<KnowledgeChunk> citationChunks = List.of();
        String ruleContext = null;
        boolean ragGateAllowed = true;
        String effectiveQuery = null;
        if (type == AssistantType.RULE || type == AssistantType.AGENT) {
            effectiveQuery = rewriteRuleQuery(request.message(), history, chatId, traceId);
            RagResult ragResult = hybridRetriever.retrieve(effectiveQuery);
            citationChunks = ragResult.knowledgeChunks();
            EvidenceGate.GateResult gate = evidenceGate.evaluate(ragResult);
            ragGateAllowed = gate.allowed();
            if (type == AssistantType.RULE && !gate.allowed()) {
                aiMetrics.answerGuard(type, "retrieval", "refused");
                return refuseSync(chatId, userId, traceId, type, "rag-guard", TokenUsage.EMPTY, start,
                        "RAG_EVIDENCE_" + gate.reason());
            }
            aiMetrics.answerGuard(type, "retrieval", gate.allowed() ? "pass" : "agent-defer");
            if (type == AssistantType.RULE && resolved.chatClient().isEmpty()) {
                // 规则助手未配置模型时仍可离线回答：直接返回检索原文，不视为失败
                String offlineAnswer = knowledgeBase.formatOfflineAnswer(request.message(), citationChunks);
                String answer = CitationFormatter.appendSources(offlineAnswer, citationChunks);
                chatMessageRepository.save(newMessage(chatId, "assistant", answer, 0));
                aiTraceRecorder.record(traceId, chatId, userId, "rag-" + ragResult.mode().name().toLowerCase(),
                        type, TokenUsage.EMPTY, cost(start), true, "");
                aiMetrics.chatResult("success");
                return new ChatSyncResponse(chatId, answer, CitationFormatter.sources(citationChunks));
            }
            // agent 的纯规则回答仍需证据门槛；门槛未过时先不把弱证据交给模型，
            // 后续若模型调用了工具，则以工具证据救援。
            ruleContext = type == AssistantType.RULE || gate.allowed()
                    ? knowledgeBase.formatContext(citationChunks) : null;
        }
        AiBudgetService.BudgetDecision budget = checkBudget(userId, chatId);
        if (budget.exhausted()) {
            return budgetDegradeSync(chatId, userId, traceId, type, request.message(), history,
                    citationChunks, start);
        }
        boolean cacheEligible = type == AssistantType.RULE && ragGateAllowed
                && RuleAnswerCachePolicy.isEligible(history, request.message(), effectiveQuery);
        if (cacheEligible) {
            Optional<AnswerCacheService.CachedAnswer> cached = answerCacheService.get(
                    effectiveQuery, resolved.modelId(), knowledgeVersionId());
            if (cached.isPresent()) {
                return cacheHitSync(chatId, userId, traceId, type, cached.get(), start);
            }
        }

        if (resolved.chatClient().isEmpty()) {
            aiMetrics.chatResult("fail");
            aiTraceRecorder.record(traceId, chatId, userId, aiModelStatus.getModelName(), type, TokenUsage.EMPTY,
                    cost(start), false, "AI_MODEL_NOT_CONFIGURED");
            throw new BusinessException(ResultCode.AI_MODEL_NOT_CONFIGURED, aiModelStatus.getNotConfiguredMessage());
        }

        PiiMaskingContext pii = new PiiMaskingContext();
        String maskedMessage;
        List<ChatMessage> maskedHistory;
        try {
            maskedMessage = pii.mask(request.message());
            maskedHistory = maskHistory(history, pii);
        } catch (PiiMaskingException e) {
            throw failSyncPii(chatId, userId, traceId, type, start, e);
        }

        RuntimeException lastFailure = null;
        String lastModelId = null;
        boolean attempted = false;
        List<String> candidates = aiModelRegistry.fallbackCandidates(resolved.modelId(), type.getCode());
        for (int index = 0; index < candidates.size(); index++) {
            String modelId = candidates.get(index);
            Optional<ChatClient> client = aiModelRegistry.client(modelId);
            if (client.isEmpty()) {
                continue;
            }
            ModelCircuitBreaker breaker = modelCircuitBreakerRegistry.breaker(modelId);
            if (!breaker.allowRequest()) {
                continue;
            }
            attempted = true;
            lastModelId = modelId;
            AiCallContext callContext = new AiCallContext(userId, chatId, traceId, type, modelId,
                    agentAiProperties.getToolCalling().getMaxRounds());
            ChatResponse response;
            try {
                response = buildRequestSpec(client.get(), type, ruleContext, maskedHistory, maskedMessage,
                        userId, chatId, callContext, pii).call().chatResponse();
            } catch (RuntimeException e) {
                boolean retryable = ModelErrorClassifier.isRetryable(e);
                boolean canFallback = retryable && callContext.toolRounds() == 0 && index + 1 < candidates.size();
                if (retryable) {
                    breaker.recordFailure();
                } else {
                    breaker.recordReachable();
                }
                lastFailure = e;
                log.warn("同步调用模型失败 conversationId={} model={} retryable={} canFallback={}",
                        chatId, modelId, retryable, canFallback, e);
                if (canFallback) {
                    aiMetrics.modelFallback(modelId, candidates.get(index + 1), "retry");
                    continue;
                }
                break;
            }
            if (response == null) {
                lastFailure = new IllegalStateException("模型返回为空");
                breaker.recordFailure();
                if (callContext.toolRounds() == 0 && index + 1 < candidates.size()) {
                    aiMetrics.modelFallback(modelId, candidates.get(index + 1), "retry");
                    continue;
                }
                break;
            }
            breaker.recordSuccess();
            try {
                if (ToolCallDecisions.isAwaitingDecision(response)) {
                    return handleSyncConfirmationPaused(chatId, userId, traceId, type, modelId, response, start);
                }
                return finishSyncAnswer(chatId, userId, traceId, type, modelId, response, citationChunks, pii,
                        start, maskedMessage, callContext, ragGateAllowed, effectiveQuery, cacheEligible);
            } catch (PiiMaskingException e) {
                throw failSyncPii(chatId, userId, traceId, type, start, e);
            }
        }

        if (!attempted) {
            return degradeSyncChat(chatId, userId, traceId, type, request.message(), citationChunks, start);
        }
        aiMetrics.chatResult("fail");
        aiTraceRecorder.record(traceId, chatId, userId, Objects.toString(lastModelId, aiModelStatus.getModelName()),
                type, TokenUsage.EMPTY, cost(start), false,
                lastFailure == null ? "unknown" : lastFailure.getMessage());
        throw new BusinessException(ResultCode.AI_SERVICE_UNAVAILABLE, "AI 服务调用失败，请稍后重试。");
    }

    private ChatSyncResponse finishSyncAnswer(String chatId, Long userId, String traceId, AssistantType type,
                                              String modelId, ChatResponse response,
                                              List<KnowledgeChunk> citationChunks, PiiMaskingContext pii,
                                              long start, String maskedMessage, AiCallContext callContext,
                                              boolean ragGateAllowed, String cacheQuestion,
                                              boolean cacheEligible) {
        String rawAnswer = ChatResponseReader.extractText(response);
        String answer = pii.restore(rawAnswer);
        if (answer.isBlank()) {
            answer = EMPTY_ANSWER;
        }
        TokenUsage usage = ChatResponseReader.mergeUsage(ChatResponseReader.extractUsage(response), callContext.accumulatedUsage());
        List<KnowledgeChunk> sources = citationChunks;
        boolean refused = false;
        String traceError = "";
        List<String> evidence = evidenceFor(type, citationChunks, callContext);
        if (type == AssistantType.AGENT && !ragGateAllowed && callContext.toolEvidence().isEmpty()) {
            // 纯规则问答仍未过检索门槛：没有工具证据可救援时按 fail-closed 拒答。
            answer = agentAiProperties.getGuard().getRefusalReply();
            sources = List.of();
            refused = true;
            traceError = "RAG_EVIDENCE_AGENT_NO_TOOL";
        } else if (!evidence.isEmpty() && agentAiProperties.getGuard().isEnabled()) {
            JudgeOutcome outcome = answerJudgeService.judge(maskedMessage,
                    rawAnswer.isBlank() ? answer : rawAnswer, evidence, modelId);
            usage = ChatResponseReader.mergeUsage(usage, outcome.usage());
            aiMetrics.answerGuard(type, "judge", judgeMetricResult(outcome));
            if (outcome.judged() && outcome.verdict() == JudgeVerdict.UNSUPPORTED) {
                answer = agentAiProperties.getGuard().getRefusalReply();
                sources = List.of();
                refused = true;
                traceError = outcome.reason();
            } else if (outcome.judged() && outcome.verdict() == JudgeVerdict.PARTIAL) {
                answer = answer + agentAiProperties.getGuard().getPartialNotice();
            }
        }
        answer = SensitiveOutputFilter.sanitize(answer, refused);
        String answerWithSources = CitationFormatter.appendSources(answer, sources);
        chatMessageRepository.save(newMessage(chatId, "assistant", answerWithSources, usage.totalTokens()));
        refreshSummary(chatId);
        aiTraceRecorder.record(traceId, chatId, userId, modelId, type, usage, cost(start), !refused, traceError);
        aiMetrics.chatResult(refused ? "refused" : "success");
        aiMetrics.recordTokens(usage.totalTokens());
        aiBudgetService.record(userId, chatId, usage.totalTokens());
        if (cacheEligible && type == AssistantType.RULE && !refused) {
            answerCacheService.put(cacheQuestion, modelId, knowledgeVersionId(), answerWithSources,
                    CitationFormatter.sources(sources));
        }
        return new ChatSyncResponse(chatId, answerWithSources, CitationFormatter.sources(sources));
    }

    private ChatSyncResponse handleSyncConfirmationPaused(String chatId, Long userId, String traceId,
                                                          AssistantType type, String modelId,
                                                          ChatResponse response, long start) {
        // 同步接口没有 SSE 确认通道：不执行写工具，只告知用户去流式聊天里确认
        String message = "该操作需要你的确认后才能执行。请在前端聊天窗口中使用助手，在确认卡片中确认操作摘要后再继续；本次不会执行任何写操作。";
        TokenUsage usage = ChatResponseReader.extractUsage(response);
        chatMessageRepository.save(newMessage(chatId, "assistant", message, usage.totalTokens()));
        aiTraceRecorder.record(traceId, chatId, userId, modelId, type, usage, cost(start), true, "");
        aiMetrics.chatResult("success");
        aiMetrics.recordTokens(usage.totalTokens());
        return new ChatSyncResponse(chatId, message, List.of());
    }

    private BusinessException failSyncPii(String chatId, Long userId, String traceId, AssistantType type,
                                          long start, PiiMaskingException e) {
        log.warn("PII 脱敏失败，拒绝模型调用 conversationId={}", chatId, e);
        aiMetrics.chatResult("fail");
        aiTraceRecorder.record(traceId, chatId, userId, "pii-mask", type, TokenUsage.EMPTY, cost(start), false,
                "PII_MASKING_FAILED");
        return new BusinessException(ResultCode.AI_SERVICE_UNAVAILABLE, PII_FAILED_MESSAGE);
    }

    // ---------------------------------------------------------------------
    // 写操作两步确认：用户点击确认/取消
    // ---------------------------------------------------------------------

    @Override
    public SseEmitter approveConfirmation(String confirmationId, Long userId, String traceId) {
        ConfirmationRecord record = requireOwnedConfirmation(confirmationId, userId);
        if (aiModelRegistry.client(record.modelId()).isEmpty()) {
            confirmationStore.take(confirmationId);
            throw new BusinessException(ResultCode.AI_MODEL_NOT_CONFIGURED, aiModelStatus.getNotConfiguredMessage());
        }
        ConfirmationRecord taken = takeConfirmation(confirmationId);
        if (!taken.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权处理该确认单");
        }
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        String trace = traceId == null || traceId.isBlank() ? taken.traceId() : traceId;
        agentChatExecutor.execute(() -> resumeConfirmed(emitter, taken, trace));
        return emitter;
    }

    @Override
    public void rejectConfirmation(String confirmationId, Long userId) {
        requireOwnedConfirmation(confirmationId, userId);
        ConfirmationRecord taken = takeConfirmation(confirmationId);
        String tools = taken.items().stream().map(ConfirmationItem::toolName).
                filter(Objects::nonNull).distinct().collect(Collectors.joining(","));
        toolAuditRecorder.record("confirm-reject:" + tools, userId, taken.chatId(), 0L, "用户拒绝", null);
        chatMessageRepository.save(newMessage(taken.chatId(), "user", "已取消", 0));
        chatMessageRepository.save(newMessage(taken.chatId(), "assistant",
                "已取消本次操作，不会执行下单或占用库存。", 0));
    }

    private ConfirmationRecord requireOwnedConfirmation(String confirmationId, Long userId) {
        ConfirmationRecord record;
        try {
            record = confirmationStore.find(confirmationId).
                    orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, CONFIRMATION_EXPIRED_MESSAGE));
        } catch (ConfirmationUnavailableException e) {
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, e.getMessage());
        }
        if (!record.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权处理该确认单");
        }
        if (record.expiresAt() <= System.currentTimeMillis()) {
            try {
                confirmationStore.take(confirmationId);
            } catch (RuntimeException ignored) {
                // 过期确认单清理失败不影响拒绝本次操作
            }
            throw new BusinessException(ResultCode.NOT_FOUND, CONFIRMATION_EXPIRED_MESSAGE);
        }
        return record;
    }

    private ConfirmationRecord takeConfirmation(String confirmationId) {
        try {
            return confirmationStore.take(confirmationId).
                    orElseThrow(() -> new BusinessException(ResultCode.CONFLICT, "确认单已处理，请勿重复操作"));
        } catch (ConfirmationUnavailableException e) {
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, e.getMessage());
        }
    }

    /**
     * 用户确认后的续跑：重建暂停时的消息与工具调用，用一次性决策执行被确认的工具，再让模型基于工具结果作最终回答。
     */
    private void resumeConfirmed(SseEmitter emitter, ConfirmationRecord record, String traceId) {
        long start = System.currentTimeMillis();
        AssistantType type = AssistantType.fromCode(record.assistantType());
        String modelId = record.modelId();
        try {
            ChatClient chatClient = aiModelRegistry.client(modelId).
                    orElseThrow(() -> new BusinessException(ResultCode.AI_MODEL_NOT_CONFIGURED,
                            aiModelStatus.getNotConfiguredMessage()));
            PiiMaskingContext pii = new PiiMaskingContext(record.piiMapping());
            AiCallContext callContext = new AiCallContext(record.userId(), record.chatId(), traceId, type, modelId,
                    agentAiProperties.getToolCalling().getMaxRounds());
            callContext.seedModelRound(record.round());

            chatMessageRepository.save(newMessage(record.chatId(), "user", "已确认", 0));
            List<Message> messages = rebuildMessages(record);
            AssistantMessage assistantMessage = rebuildAssistantMessage(record);
            ChatResponse pausedResponse = ChatResponse.builder().
                    generations(List.of(new Generation(assistantMessage))).build();
            ToolCallback[] callbacks = chatToolFactory.callbacksFor(type, record.userId(), record.chatId(), pii, true);
            ChatOptions options = DefaultToolCallingChatOptions.builder().
                    toolCallbacks(callbacks).
                    toolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY, callContext)).
                    build();
            Prompt toolPrompt = new Prompt(messages, options);
            chatConfirmationService.revalidateApprovedWriteTools(record);
            ToolCallDecision[] decisions = record.items().stream().
                    map(item -> ToolCallDecision.allow(item.toolCallKey())).
                    toArray(ToolCallDecision[]::new);
            long toolStart = System.currentTimeMillis();
            ToolExecutionResult result;
            try {
                result = toolCallingManager.executeToolCalls(toolPrompt, pausedResponse, ToolCallDecisions.of(decisions));
            } finally {
                String tools = record.items().stream().map(ConfirmationItem::toolName).
                        filter(Objects::nonNull).distinct().collect(Collectors.joining(","));
                toolAuditRecorder.record("confirm-approve:" + tools, record.userId(), record.chatId(),
                        System.currentTimeMillis() - toolStart, "用户已确认", null);
            }
            streamResumedAnswer(emitter, chatClient, record, type, callContext, result.conversationHistory(),
                    traceId, start, pii);
        } catch (BusinessException e) {
            handleResumeFailure(emitter, record, traceId, type, modelId, start, e.getMessage());
        } catch (PiiMaskingException e) {
            log.warn("确认续跑 PII 处理失败 conversationId={}", record.chatId(), e);
            handleResumeFailure(emitter, record, traceId, type, modelId, start,
                    "隐私保护处理失败，本次操作已终止，请到「我的订单」核对是否产生订单。");
        } catch (RuntimeException e) {
            log.warn("确认续跑执行失败 conversationId={}", record.chatId(), e);
            handleResumeFailure(emitter, record, traceId, type, modelId, start,
                    "操作执行失败，请稍后重试或到「我的订单」核对结果。");
        }
    }

    private List<Message> rebuildMessages(ConfirmationRecord record) {
        List<Message> messages = new ArrayList<>();
        if (StringUtils.hasText(record.systemPrompt())) {
            messages.add(new SystemMessage(record.systemPrompt()));
        }
        if (record.history() != null) {
            for (ConfirmationMessage message : record.history()) {
                if ("user".equals(message.role())) {
                    messages.add(new UserMessage(message.content()));
                } else if ("assistant".equals(message.role())) {
                    messages.add(new AssistantMessage(message.content()));
                }
            }
        }
        messages.add(new UserMessage(record.userMessage()));
        messages.add(rebuildAssistantMessage(record));
        return messages;
    }

    private AssistantMessage rebuildAssistantMessage(ConfirmationRecord record) {
        List<AssistantMessage.ToolCall> toolCalls = record.assistantToolCalls() == null ? List.of()
                : record.assistantToolCalls().stream().
                map(call -> new AssistantMessage.ToolCall(call.id(), call.type(), call.name(), call.arguments())).
                toList();
        return AssistantMessage.builder().
                content(record.assistantContent() == null ? "" : record.assistantContent()).
                toolCalls(toolCalls).
                build();
    }

    private void streamResumedAnswer(SseEmitter emitter, ChatClient chatClient, ConfirmationRecord record,
                                     AssistantType type, AiCallContext callContext, List<Message> messages,
                                     String traceId, long start, PiiMaskingContext pii) {
        StringBuilder answer = new StringBuilder();
        StringBuilder rawAnswer = new StringBuilder();
        PiiMaskingContext.StreamingRestorer restorer = pii.streamingRestorer();
        AtomicReference<ChatResponse> lastResponse = new AtomicReference<>();
        AtomicReference<PiiMaskingException> restoreFailure = new AtomicReference<>();
        chatClient.prompt().
                messages(messages).
                toolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY, callContext)).
                stream().
                chatResponse().
                subscribe(chunk -> {
                    ChatResponse response = chunk;
                    if (response == null || restoreFailure.get() != null) {
                        return;
                    }
                    if (ChatResponseReader.hasUsage(response)) {
                        lastResponse.set(response);
                    }
                    String text = ChatResponseReader.extractText(response);
                    if (text.isEmpty()) {
                        return;
                    }
                    try {
                        rawAnswer.append(text);
                        String restored = restorer.append(text);
                        if (!restored.isEmpty()) {
                            answer.append(restored);
                        }
                    } catch (PiiMaskingException e) {
                        restoreFailure.set(e);
                    }
                }, error -> handleResumedStreamError(emitter, record, traceId, type, record.modelId(), start, error),
                () -> {
                    if (restoreFailure.get() != null) {
                        log.warn("确认续跑回答 PII 还原失败 conversationId={}", record.chatId(), restoreFailure.get());
                        handleResumedStreamError(emitter, record, traceId, type, record.modelId(), start,
                                restoreFailure.get());
                        return;
                    }
                    try {
                        String tail = restorer.flush();
                        if (!tail.isEmpty()) {
                            answer.append(tail);
                        }
                        String full = answer.toString().isBlank() ? EMPTY_ANSWER : answer.toString();
                        TokenUsage usage = ChatResponseReader.mergeUsage(ChatResponseReader.extractUsage(lastResponse.get()),
                                callContext.accumulatedUsage());
                        boolean refused = false;
                        String traceError = "";
                        List<String> evidence = callContext.toolEvidence();
                        if (!evidence.isEmpty() && agentAiProperties.getGuard().isEnabled()) {
                            JudgeOutcome outcome = answerJudgeService.judge(record.userMessage(),
                                    rawAnswer.toString().isBlank() ? full : rawAnswer.toString(),
                                    evidence, record.modelId());
                            usage = ChatResponseReader.mergeUsage(usage, outcome.usage());
                            aiMetrics.answerGuard(type, "judge", judgeMetricResult(outcome));
                            if (outcome.judged() && outcome.verdict() == JudgeVerdict.UNSUPPORTED) {
                                full = agentAiProperties.getGuard().getRefusalReply();
                                refused = true;
                                traceError = outcome.reason();
                            } else if (outcome.judged() && outcome.verdict() == JudgeVerdict.PARTIAL) {
                                full = full + agentAiProperties.getGuard().getPartialNotice();
                            }
                        }
                        full = SensitiveOutputFilter.sanitize(full, refused);
                        chatEventSender.sendMessage(emitter, full);
                        chatMessageRepository.save(newMessage(record.chatId(), "assistant", full, usage.totalTokens()));
                        refreshSummary(record.chatId());
                        aiTraceRecorder.record(traceId, record.chatId(), record.userId(), record.modelId(), type,
                                usage, cost(start), !refused, traceError);
                        aiMetrics.chatResult(refused ? "refused" : "success");
                        aiMetrics.recordTokens(usage.totalTokens());
                        aiBudgetService.record(record.userId(), record.chatId(), usage.totalTokens());
                    } catch (RuntimeException e) {
                        // 完成事件必须照常发出，否则前端一直等待 done 而超时
                        log.warn("确认续跑回答落库失败 conversationId={}", record.chatId(), e);
                    }
                    chatEventSender.sendDone(emitter, record.chatId(), traceId);
                });
    }

    private void handleResumedStreamError(SseEmitter emitter, ConfirmationRecord record, String traceId,
                                          AssistantType type, String modelId, long start, Throwable error) {
        aiMetrics.chatResult("fail");
        log.warn("确认续跑回答生成失败 conversationId={} model={}", record.chatId(), modelId, error);
            String message = "操作已提交，但 AI 回复生成失败。请到「我的订单」核对操作结果，不要重复操作。";
        try {
            chatMessageRepository.save(newMessage(record.chatId(), "assistant", message, 0));
        } catch (RuntimeException e) {
            log.warn("确认续跑失败提示落库失败 conversationId={}", record.chatId(), e);
        }
        aiTraceRecorder.record(traceId, record.chatId(), record.userId(), modelId, type, TokenUsage.EMPTY,
                cost(start), false, error == null ? "unknown" : error.getMessage());
        chatEventSender.sendMessage(emitter, message);
        chatEventSender.sendDone(emitter, record.chatId(), traceId);
    }

    private void handleResumeFailure(SseEmitter emitter, ConfirmationRecord record, String traceId,
                                     AssistantType type, String modelId, long start, String message) {
        aiMetrics.chatResult("fail");
        String safeMessage = StringUtils.hasText(message) ? message : "操作执行失败，请稍后重试。";
        try {
            chatMessageRepository.save(newMessage(record.chatId(), "assistant", safeMessage, 0));
        } catch (RuntimeException e) {
            log.warn("确认续跑失败提示落库失败 conversationId={}", record.chatId(), e);
        }
        aiTraceRecorder.record(traceId, record.chatId(), record.userId(), modelId, type, TokenUsage.EMPTY,
                cost(start), false, "CONFIRM_EXECUTION_FAILED");
        chatEventSender.sendMessage(emitter, safeMessage);
        chatEventSender.sendDone(emitter, record.chatId(), traceId);
    }

    // ---------------------------------------------------------------------
    // 流式聊天
    // ---------------------------------------------------------------------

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
            if (!aiRateLimitService.tryAcquire(userId)) {
                rateLimitedStream(emitter, chatId, userId, traceId, type, start);
                return;
            }

            final ResolvedModel resolved = resolveModel(request.model(), type.getCode());

            List<KnowledgeChunk> chunks = List.of();
            String ruleContext = null;
            boolean ragGateAllowed = true;
            String effectiveQuery = null;
            if (type == AssistantType.RULE || type == AssistantType.AGENT) {
                effectiveQuery = rewriteRuleQuery(request.message(), history, chatId, traceId);
                RagResult ragResult = hybridRetriever.retrieve(effectiveQuery);
                chunks = ragResult.knowledgeChunks();
                EvidenceGate.GateResult gate = evidenceGate.evaluate(ragResult);
                ragGateAllowed = gate.allowed();
                if (type == AssistantType.RULE && !gate.allowed()) {
                    aiMetrics.answerGuard(type, "retrieval", "refused");
                    refuseStreamChat(emitter, chatId, userId, traceId, type, "rag-guard",
                            "RAG_EVIDENCE_" + gate.reason(), start);
                    return;
                }
                aiMetrics.answerGuard(type, "retrieval", gate.allowed() ? "pass" : "agent-defer");
                if (type == AssistantType.RULE && resolved.chatClient().isEmpty()) {
                    // 规则助手未配置模型时仍可离线回答：直接返回检索原文，不视为失败
                    String offlineAnswer = knowledgeBase.formatOfflineAnswer(request.message(), chunks);
                    chatMessageRepository.save(newMessage(chatId, "assistant",
                            CitationFormatter.appendSources(offlineAnswer, chunks), 0));
                    aiTraceRecorder.record(traceId, chatId, userId, "rag-" + ragResult.mode().name().toLowerCase(),
                            type, TokenUsage.EMPTY, cost(start), true, "");
                    aiMetrics.chatResult("success");
                    chatEventSender.sendMessage(emitter, offlineAnswer);
                    chatEventSender.sendCitation(emitter, chunks);
                    chatEventSender.sendDone(emitter, chatId, traceId);
                    return;
                }
                ruleContext = type == AssistantType.RULE || gate.allowed()
                        ? knowledgeBase.formatContext(chunks) : null;
            }
            final List<KnowledgeChunk> citationChunks = chunks;
            AiBudgetService.BudgetDecision budget = checkBudget(userId, chatId);
            if (budget.exhausted()) {
                budgetDegradeStream(emitter, chatId, userId, traceId, type, request.message(), history,
                        citationChunks, start);
                return;
            }
            boolean cacheEligible = type == AssistantType.RULE && ragGateAllowed
                    && RuleAnswerCachePolicy.isEligible(history, request.message(), effectiveQuery);
            if (cacheEligible) {
                Optional<AnswerCacheService.CachedAnswer> cached = answerCacheService.get(
                        effectiveQuery, resolved.modelId(), knowledgeVersionId());
                if (cached.isPresent()) {
                    cacheHitStream(emitter, chatId, userId, traceId, type, cached.get(), start);
                    return;
                }
            }

            if (resolved.chatClient().isEmpty()) {
                String message = aiModelStatus.getNotConfiguredMessage();
                chatMessageRepository.save(newMessage(chatId, "assistant", message, 0));
                aiTraceRecorder.record(traceId, chatId, userId, aiModelStatus.getModelName(), type,
                        TokenUsage.EMPTY, cost(start), false, "AI_MODEL_NOT_CONFIGURED");
                aiMetrics.chatResult("fail");
                chatEventSender.sendMessage(emitter, message);
                chatEventSender.sendDone(emitter, chatId, traceId);
                return;
            }

            PiiMaskingContext pii = new PiiMaskingContext();
            String maskedMessage;
            List<ChatMessage> maskedHistory;
            try {
                maskedMessage = pii.mask(request.message());
                maskedHistory = maskHistory(history, pii);
            } catch (PiiMaskingException e) {
                handleStreamPiiSetupFailure(emitter, chatId, userId, traceId, type, start, e);
                return;
            }

            StreamData data = new StreamData(type, userId, chatId, traceId, request.message(), ruleContext,
                    citationChunks, maskedHistory, maskedMessage, pii,
                    aiModelRegistry.fallbackCandidates(resolved.modelId(), type.getCode()), start, ragGateAllowed,
                    effectiveQuery, cacheEligible);
            streamNext(emitter, data, 0, false, null, null);
        } catch (BusinessException e) {
            // 会话校验等业务失败：把可展示的中文提示原样推给客户端，不计入模型熔断
            aiMetrics.chatResult("fail");
            log.warn("流式聊天业务校验失败 userId={} traceId={}", userId, traceId, e);
            chatEventSender.sendMessage(emitter, e.getMessage());
            chatEventSender.sendDone(emitter, "", traceId);
        } catch (RuntimeException e) {
            // 这里是建会话/落库/检索等非模型异常：只记请求失败指标，不计入模型熔断，
            // 否则数据库抖动会把模型熔断误打开
            aiMetrics.chatResult("fail");
            log.error("流式聊天处理失败 userId={} traceId={}", userId, traceId, e);
            chatEventSender.sendMessage(emitter, "AI 助手处理失败，请稍后重试。");
            chatEventSender.sendDone(emitter, "", traceId);
        }
    }

    /**
     * 逐个候选模型尝试流式调用。只有首个模型在“未输出任何内容且未执行任何工具”前失败，
     * 才允许切换下一个模型；一旦开始输出或工具已产生副作用，只报错不切换，避免重复动作。
     */
    private void streamNext(SseEmitter emitter, StreamData data, int fromIndex, boolean attempted,
                            String lastModelId, Throwable lastError) {
        for (int index = fromIndex; index < data.candidates().size(); index++) {
            String modelId = data.candidates().get(index);
            Optional<ChatClient> client = aiModelRegistry.client(modelId);
            if (client.isEmpty()) {
                continue;
            }
            ModelCircuitBreaker breaker = modelCircuitBreakerRegistry.breaker(modelId);
            if (!breaker.allowRequest()) {
                continue;
            }
            final int currentIndex = index;
            final String currentModelId = modelId;
            AiCallContext callContext = new AiCallContext(data.userId(), data.chatId(), data.traceId(), data.type(),
                    currentModelId, agentAiProperties.getToolCalling().getMaxRounds());
            StreamAttempt attempt = new StreamAttempt(currentModelId, callContext, data.pii());
            ChatClient.ChatClientRequestSpec spec;
            try {
                spec = buildRequestSpec(client.get(), data.type(), data.ruleContext(), data.maskedHistory(),
                        data.maskedMessage(), data.userId(), data.chatId(), callContext, data.pii());
            } catch (RuntimeException e) {
                breaker.recordReachable();
                handleStreamError(emitter, data, currentModelId, e);
                return;
            }
            spec.stream().chatResponse().subscribe(
                    chunk -> onStreamChunk(emitter, attempt, chunk),
                    error -> {
                        boolean retryable = ModelErrorClassifier.isRetryable(error);
                        if (retryable) {
                            breaker.recordFailure();
                        } else {
                            breaker.recordReachable();
                        }
                        boolean canFallback = retryable && !attempt.emittedAny && callContext.toolRounds() == 0
                                && currentIndex + 1 < data.candidates().size();
                        log.warn("流式调用模型失败 conversationId={} model={} retryable={} canFallback={}",
                                data.chatId(), currentModelId, retryable, canFallback, error);
                        if (canFallback) {
                            aiMetrics.modelFallback(currentModelId, data.candidates().get(currentIndex + 1), "retry");
                            streamNext(emitter, data, currentIndex + 1, true, currentModelId, error);
                            return;
                        }
                        handleStreamError(emitter, data, currentModelId, error);
                    },
                    () -> {
                        breaker.recordSuccess();
                        if (attempt.pausedResponse != null) {
                            handleStreamConfirmationPaused(emitter, data, attempt, callContext);
                        } else {
                            handleStreamComplete(emitter, data, attempt);
                        }
                    });
            return;
        }
        if (!attempted) {
            degradeStreamChat(emitter, data);
        } else {
            handleStreamError(emitter, data, lastModelId, lastError);
        }
    }

    private void onStreamChunk(SseEmitter emitter, StreamAttempt attempt, ChatResponse response) {
        if (response == null) {
            return;
        }
        if (ToolCallDecisions.isAwaitingDecision(response)) {
            attempt.pausedResponse = response;
        }
        if (ChatResponseReader.hasUsage(response)) {
            attempt.lastResponse = response;
        }
        if (attempt.piiFailure != null) {
            return;
        }
        String text = ChatResponseReader.extractText(response);
        if (text.isEmpty()) {
            return;
        }
        try {
            // 流式回答先完整缓冲，等生成结束做证据裁判后再一次性输出，避免未经校验的内容先发给用户
            attempt.rawAnswer.append(text);
            String restored = attempt.restorer.append(text);
            if (!restored.isEmpty()) {
                attempt.emittedAny = true;
                attempt.answer.append(restored);
            }
        } catch (PiiMaskingException e) {
            attempt.piiFailure = e;
        }
    }

    private void handleStreamComplete(SseEmitter emitter, StreamData data, StreamAttempt attempt) {
        if (attempt.piiFailure != null) {
            handlePiiStreamFailure(emitter, data, attempt.piiFailure);
            return;
        }
        String answer;
        try {
            String tail = attempt.restorer.flush();
            if (!tail.isEmpty()) {
                attempt.answer.append(tail);
            }
            answer = attempt.answer.toString().isBlank() ? EMPTY_ANSWER : attempt.answer.toString();
        } catch (PiiMaskingException e) {
            handlePiiStreamFailure(emitter, data, e);
            return;
        }
        TokenUsage usage = ChatResponseReader.mergeUsage(ChatResponseReader.extractUsage(attempt.lastResponse), attempt.callContext.accumulatedUsage());
        List<KnowledgeChunk> sources = data.citationChunks();
        boolean refused = false;
        String traceError = "";
        List<String> evidence = evidenceFor(data.type(), data.citationChunks(), attempt.callContext);
        if (data.type() == AssistantType.AGENT && !data.ragGateAllowed()
                && attempt.callContext.toolEvidence().isEmpty()) {
            answer = agentAiProperties.getGuard().getRefusalReply();
            sources = List.of();
            refused = true;
            traceError = "RAG_EVIDENCE_AGENT_NO_TOOL";
        } else if (!evidence.isEmpty() && agentAiProperties.getGuard().isEnabled()) {
            JudgeOutcome outcome = answerJudgeService.judge(data.maskedMessage(),
                    attempt.rawAnswer.toString().isBlank() ? answer : attempt.rawAnswer.toString(),
                    evidence, attempt.modelId);
            usage = ChatResponseReader.mergeUsage(usage, outcome.usage());
            aiMetrics.answerGuard(data.type(), "judge", judgeMetricResult(outcome));
            if (outcome.judged() && outcome.verdict() == JudgeVerdict.UNSUPPORTED) {
                answer = agentAiProperties.getGuard().getRefusalReply();
                sources = List.of();
                refused = true;
                traceError = outcome.reason();
            } else if (outcome.judged() && outcome.verdict() == JudgeVerdict.PARTIAL) {
                answer = answer + agentAiProperties.getGuard().getPartialNotice();
            }
        }
        answer = SensitiveOutputFilter.sanitize(answer, refused);
        try {
            chatEventSender.sendMessage(emitter, answer);
            String answerWithSources = CitationFormatter.appendSources(answer, sources);
            chatMessageRepository.save(newMessage(data.chatId(), "assistant", answerWithSources, usage.totalTokens()));
            refreshSummary(data.chatId());
            aiTraceRecorder.record(data.traceId(), data.chatId(), data.userId(), attempt.modelId, data.type(), usage,
                    cost(data.startedAt()), !refused, traceError);
            aiMetrics.chatResult(refused ? "refused" : "success");
            aiMetrics.recordTokens(usage.totalTokens());
            aiBudgetService.record(data.userId(), data.chatId(), usage.totalTokens());
            if (data.cacheEligible() && data.type() == AssistantType.RULE && !refused) {
                answerCacheService.put(data.effectiveQuery(), attempt.modelId, knowledgeVersionId(),
                        answerWithSources, CitationFormatter.sources(sources));
            }
            // 流式协议不变：来源作为最后一条普通 message 事件追加，前端无需改动
            chatEventSender.sendCitation(emitter, sources);
        } catch (RuntimeException e) {
            // 完成事件必须照常发出：落库失败只记日志，否则前端会一直等待 done 而超时
            log.warn("流式回答落库失败 conversationId={}", data.chatId(), e);
        }
        chatEventSender.sendDone(emitter, data.chatId(), data.traceId());
    }

    private void handlePiiStreamFailure(SseEmitter emitter, StreamData data, PiiMaskingException error) {
        log.warn("流式回答 PII 还原失败，按 fail-closed 终止输出 conversationId={}", data.chatId(), error);
        aiMetrics.chatResult("fail");
        aiTraceRecorder.record(data.traceId(), data.chatId(), data.userId(), "pii-mask", data.type(),
                TokenUsage.EMPTY, cost(data.startedAt()), false, "PII_MASKING_FAILED");
        try {
            chatMessageRepository.save(newMessage(data.chatId(), "assistant", PII_FAILED_MESSAGE, 0));
        } catch (RuntimeException e) {
            log.warn("PII 失败提示落库失败 conversationId={}", data.chatId(), e);
        }
        chatEventSender.sendMessage(emitter, PII_FAILED_MESSAGE);
        chatEventSender.sendDone(emitter, data.chatId(), data.traceId());
    }

    private void handleStreamPiiSetupFailure(SseEmitter emitter, String chatId, Long userId, String traceId,
                                             AssistantType type, long start, PiiMaskingException error) {
        log.warn("PII 脱敏失败，拒绝模型调用 conversationId={}", chatId, error);
        aiMetrics.chatResult("fail");
        aiTraceRecorder.record(traceId, chatId, userId, "pii-mask", type, TokenUsage.EMPTY, cost(start), false,
                "PII_MASKING_FAILED");
        try {
            chatMessageRepository.save(newMessage(chatId, "assistant", PII_FAILED_MESSAGE, 0));
        } catch (RuntimeException e) {
            log.warn("PII 失败提示落库失败 conversationId={}", chatId, e);
        }
        chatEventSender.sendMessage(emitter, PII_FAILED_MESSAGE);
        chatEventSender.sendDone(emitter, chatId, traceId);
    }

    private void handleStreamConfirmationPaused(SseEmitter emitter, StreamData data, StreamAttempt attempt,
                                                AiCallContext callContext) {
        ChatResponse paused = attempt.pausedResponse;
        if (paused == null || paused.getResult() == null || paused.getResult().getOutput() == null) {
            handleStreamError(emitter, data, attempt.modelId, new IllegalStateException("暂停响应缺少工具调用"));
            return;
        }
        TokenUsage usage = ChatResponseReader.mergeUsage(ChatResponseReader.extractUsage(attempt.lastResponse), callContext.accumulatedUsage());
        AssistantMessage assistant = paused.getResult().getOutput();
        List<AssistantMessage.ToolCall> calls = assistant.getToolCalls() == null ? List.of() : assistant.getToolCalls();
        List<ConfirmationToolCall> toolCalls = calls.stream().
                map(call -> new ConfirmationToolCall(call.id(), call.type(), call.name(), call.arguments())).
                toList();
        List<String> keys = ToolCallDecisions.toolCallKeys(assistant);
        List<String> awaitingKeys = ToolCallDecisions.awaitingDecision(paused);
        List<ConfirmationItem> items = new ArrayList<>();
        try {
            for (String key : awaitingKeys) {
                int index = keys.indexOf(key);
                if (index < 0 || index >= calls.size()) {
                    continue;
                }
                items.add(chatConfirmationService.buildConfirmationItem(key, calls.get(index), data.userId(), data.chatId()));
            }
        } catch (RuntimeException e) {
            log.warn("预校验待确认工具调用失败 conversationId={}", data.chatId(), e);
            items = List.of(new ConfirmationItem("", "", "unknown", null, null, null, null,
                    List.of(), null, null, "无法解析待确认的工具调用"));
        }
        if (items.isEmpty()) {
            handleStreamError(emitter, data, attempt.modelId, new IllegalStateException("没有可用的待确认工具调用"));
            return;
        }
        ConfirmationItem failedItem = items.stream().filter(item -> !item.ok()).findFirst().orElse(null);
        if (failedItem != null) {
            String message = CONFIRMATION_PREVIEW_FAILED.formatted(
                    StringUtils.hasText(failedItem.error()) ? failedItem.error() : "订单信息校验失败");
            try {
                chatMessageRepository.save(newMessage(data.chatId(), "assistant", message, 0));
            } catch (RuntimeException e) {
                log.warn("下单预校验失败提示落库失败 conversationId={}", data.chatId(), e);
            }
            aiTraceRecorder.record(data.traceId(), data.chatId(), data.userId(), attempt.modelId, data.type(),
                    usage, cost(data.startedAt()), false, "CONFIRM_PREVIEW_FAILED");
            aiBudgetService.record(data.userId(), data.chatId(), usage.totalTokens());
            aiMetrics.chatResult("fail");
            chatEventSender.sendMessage(emitter, message);
            chatEventSender.sendDone(emitter, data.chatId(), data.traceId());
            return;
        }

        String confirmationId = "conf_" + UUID.randomUUID().toString().replace("-", "");
        long now = System.currentTimeMillis();
        long expiresAt = now + Duration.ofMinutes(Math.max(1L,
                agentAiProperties.getConfirmation().getTtlMinutes())).toMillis();
        ConfirmationRecord record = new ConfirmationRecord(
                confirmationId, data.userId(), data.chatId(), data.traceId(), data.type().getCode(),
                attempt.modelId, modelSystemPrompt(data.type(), data.ruleContext(), data.userId(), data.chatId(),
                        data.pii()),
                data.maskedHistory().stream().
                        filter(message -> "user".equals(message.role()) || "assistant".equals(message.role())).
                        map(message -> new ConfirmationMessage(message.role(), message.content())).
                        toList(),
                data.maskedMessage(),
                assistant.getText() == null ? "" : assistant.getText(),
                toolCalls, items, data.pii().snapshot(), callContext.currentModelRound(), now, expiresAt);
        try {
            confirmationStore.save(record);
        } catch (ConfirmationUnavailableException e) {
            log.warn("保存确认单失败 conversationId={}", data.chatId(), e);
            String message = "写操作确认暂时不可用，请稍后重试；本次不会执行任何写操作。";
            try {
                chatMessageRepository.save(newMessage(data.chatId(), "assistant", message, 0));
            } catch (RuntimeException ignored) {
                // 提示必须送达用户，落库失败只记日志
            }
            aiTraceRecorder.record(data.traceId(), data.chatId(), data.userId(), attempt.modelId, data.type(),
                    usage, cost(data.startedAt()), false, "CONFIRMATION_UNAVAILABLE");
            aiBudgetService.record(data.userId(), data.chatId(), usage.totalTokens());
            aiMetrics.chatResult("fail");
            chatEventSender.sendMessage(emitter, message);
            chatEventSender.sendDone(emitter, data.chatId(), data.traceId());
            return;
        }
        String summary = chatConfirmationService.summarizeConfirmation(items, expiresAt);
        try {
            chatMessageRepository.save(newMessage(data.chatId(), "assistant", summary, 0));
        } catch (RuntimeException e) {
            // 确认卡片必须能展示给用户，落库失败不能阻断推送
            log.warn("确认摘要落库失败 conversationId={}", data.chatId(), e);
        }
        aiTraceRecorder.record(data.traceId(), data.chatId(), data.userId(), attempt.modelId, data.type(), usage,
                cost(data.startedAt()), true, "");
        aiMetrics.chatResult("success");
        aiMetrics.recordTokens(usage.totalTokens());
        aiBudgetService.record(data.userId(), data.chatId(), usage.totalTokens());
        chatEventSender.sendConfirmationEvent(emitter, chatConfirmationService.confirmationEventPayload(confirmationId, expiresAt, items));
        chatEventSender.sendDone(emitter, data.chatId(), data.traceId());
    }

    private void handleStreamError(SseEmitter emitter, StreamData data, String modelId, Throwable error) {
        aiMetrics.chatResult("fail");
        log.warn("流式聊天处理失败 conversationId={} model={}", data.chatId(), modelId, error);
        String friendly = "AI 服务调用失败，请稍后重试。";
        try {
            chatMessageRepository.save(newMessage(data.chatId(), "assistant", friendly, 0));
        } catch (RuntimeException e) {
            // 失败提示必须送达用户，落库失败只记日志，不能阻断推送
            log.warn("失败消息落库失败 conversationId={}", data.chatId(), e);
        }
        aiTraceRecorder.record(data.traceId(), data.chatId(), data.userId(),
                modelId == null ? "unknown" : modelId, data.type(), TokenUsage.EMPTY, cost(data.startedAt()), false,
                error == null ? "unknown" : error.getMessage());
        chatEventSender.sendMessage(emitter, friendly);
        chatEventSender.sendDone(emitter, data.chatId(), data.traceId());
    }

    private void degradeStreamChat(SseEmitter emitter, StreamData data) {
        boolean rule = data.type() == AssistantType.RULE;
        String offlineAnswer = rule
                ? knowledgeBase.formatOfflineAnswer(data.originalMessage(), data.citationChunks())
                : CIRCUIT_OPEN_ANSWER;
        String answer = rule ? CitationFormatter.appendSources(offlineAnswer, data.citationChunks()) : offlineAnswer;
        aiMetrics.chatResult("fail");
        try {
            chatMessageRepository.save(newMessage(data.chatId(), "assistant", answer, 0));
            aiTraceRecorder.record(data.traceId(), data.chatId(), data.userId(), "circuit-open", data.type(),
                    TokenUsage.EMPTY, cost(data.startedAt()), false, "CIRCUIT_OPEN");
        } catch (RuntimeException e) {
            // 熔断降级回答必须照常推送，落库失败只记日志，不能让客户端一直等待
            log.warn("熔断降级回答落库失败 conversationId={}", data.chatId(), e);
        }
        log.warn("模型均不可用，返回降级回答 conversationId={} type={}", data.chatId(), data.type().getCode());
        chatEventSender.sendMessage(emitter, offlineAnswer);
        chatEventSender.sendCitation(emitter, data.citationChunks());
        chatEventSender.sendDone(emitter, data.chatId(), data.traceId());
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
        chatEventSender.sendMessage(emitter, verdict.safeReply());
        chatEventSender.sendDone(emitter, chatId, traceId);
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
     * 所有候选模型都不可用（熔断打开或没有可用客户端）：不再发起模型调用。规则助手仍能返回离线规则原文。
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
        log.warn("模型熔断打开或没有可用模型，返回降级回答 conversationId={} type={}", chatId, type.getCode());
        return new ChatSyncResponse(chatId, answer, CitationFormatter.sources(citationChunks));
    }

    /**
     * 检索门槛不足或裁判判定不支持时的同步拒答：不调生成模型、不返回来源。
     */
    private AiBudgetService.BudgetDecision checkBudget(Long userId, String chatId) {
        AiBudgetService.BudgetDecision decision = aiBudgetService.check(userId, chatId);
        if (decision.warning() && !decision.exhausted()) {
            aiMetrics.budgetEvent("token", "warning");
            log.warn("AI 用量接近预算上限 userId={} chatId={} userUsed={}/{} sessionUsed={}/{}",
                    userId, chatId, decision.userUsed(), decision.userLimit(),
                    decision.sessionUsed(), decision.sessionLimit());
        }
        return decision;
    }

    private String knowledgeVersionId() {
        try {
            return String.valueOf(knowledgeVersionManager.current().versionId());
        } catch (RuntimeException e) {
            log.warn("读取知识库版本失败，答案缓存跳过版本精确匹配", e);
            return "unknown";
        }
    }

    private ChatSyncResponse rateLimitedSync(String chatId, Long userId, String traceId, AssistantType type,
                                             long start) {
        chatMessageRepository.save(newMessage(chatId, "assistant", RATE_LIMITED_MESSAGE, 0));
        aiTraceRecorder.record(traceId, chatId, userId, "rate-limit", type, TokenUsage.EMPTY, cost(start), false,
                "AI_RATE_LIMITED");
        aiMetrics.chatResult("blocked");
        return new ChatSyncResponse(chatId, RATE_LIMITED_MESSAGE, List.of());
    }

    private void rateLimitedStream(SseEmitter emitter, String chatId, Long userId, String traceId,
                                   AssistantType type, long start) {
        try {
            chatMessageRepository.save(newMessage(chatId, "assistant", RATE_LIMITED_MESSAGE, 0));
            aiTraceRecorder.record(traceId, chatId, userId, "rate-limit", type, TokenUsage.EMPTY, cost(start), false,
                    "AI_RATE_LIMITED");
        } catch (RuntimeException e) {
            log.warn("限流提示落库失败 conversationId={}", chatId, e);
        }
        aiMetrics.chatResult("blocked");
        chatEventSender.sendMessage(emitter, RATE_LIMITED_MESSAGE);
        chatEventSender.sendDone(emitter, chatId, traceId);
    }

    private OfflineAnswer offlineRuleAnswer(String message, List<ChatMessage> history, String chatId,
                                            String traceId, List<KnowledgeChunk> citationChunks) {
        List<KnowledgeChunk> chunks = citationChunks == null ? List.of() : citationChunks;
        if (chunks.isEmpty()) {
            try {
                chunks = hybridRetriever.retrieve(rewriteRuleQuery(message, history, chatId, traceId)).
                        knowledgeChunks();
            } catch (RuntimeException e) {
                log.warn("预算降级规则检索失败 chatId={}", chatId, e);
                chunks = List.of();
            }
        }
        String body = chunks.isEmpty()
                ? agentAiProperties.getBudget().getExhaustedReply()
                : knowledgeBase.formatOfflineAnswer(message, chunks);
        return new OfflineAnswer(CitationFormatter.appendSources(body, chunks),
                CitationFormatter.sources(chunks));
    }

    private ChatSyncResponse budgetDegradeSync(String chatId, Long userId, String traceId, AssistantType type,
                                               String message, List<ChatMessage> history,
                                               List<KnowledgeChunk> citationChunks, long start) {
        OfflineAnswer offline = offlineRuleAnswer(message, history, chatId, traceId, citationChunks);
        chatMessageRepository.save(newMessage(chatId, "assistant", offline.answer(), 0));
        refreshSummary(chatId);
        aiTraceRecorder.record(traceId, chatId, userId, "budget-rule", type, TokenUsage.EMPTY, cost(start), true,
                "BUDGET_EXHAUSTED");
        aiMetrics.budgetEvent("token", "exhausted");
        aiMetrics.chatResult("success");
        log.warn("AI 预算耗尽，降级规则离线回答 conversationId={} type={}", chatId, type.getCode());
        return new ChatSyncResponse(chatId, offline.answer(), offline.sources());
    }

    private void budgetDegradeStream(SseEmitter emitter, String chatId, Long userId, String traceId,
                                     AssistantType type, String message, List<ChatMessage> history,
                                     List<KnowledgeChunk> citationChunks, long start) {
        OfflineAnswer offline = offlineRuleAnswer(message, history, chatId, traceId, citationChunks);
        try {
            chatMessageRepository.save(newMessage(chatId, "assistant", offline.answer(), 0));
            refreshSummary(chatId);
            aiTraceRecorder.record(traceId, chatId, userId, "budget-rule", type, TokenUsage.EMPTY, cost(start), true,
                    "BUDGET_EXHAUSTED");
        } catch (RuntimeException e) {
            log.warn("预算降级回答落库失败 conversationId={}", chatId, e);
        }
        aiMetrics.budgetEvent("token", "exhausted");
        aiMetrics.chatResult("success");
        log.warn("AI 预算耗尽，降级规则离线回答 conversationId={} type={}", chatId, type.getCode());
        chatEventSender.sendMessage(emitter, offline.answer());
        chatEventSender.sendDone(emitter, chatId, traceId);
    }

    private ChatSyncResponse cacheHitSync(String chatId, Long userId, String traceId, AssistantType type,
                                          AnswerCacheService.CachedAnswer cached, long start) {
        chatMessageRepository.save(newMessage(chatId, "assistant", cached.answer(), 0));
        refreshSummary(chatId);
        aiTraceRecorder.record(traceId, chatId, userId, "cache-rule", type, TokenUsage.EMPTY, cost(start), true,
                "ANSWER_CACHE_HIT");
        aiMetrics.chatResult("success");
        return new ChatSyncResponse(chatId, cached.answer(), cached.sources());
    }

    private void cacheHitStream(SseEmitter emitter, String chatId, Long userId, String traceId, AssistantType type,
                                AnswerCacheService.CachedAnswer cached, long start) {
        try {
            chatMessageRepository.save(newMessage(chatId, "assistant", cached.answer(), 0));
            refreshSummary(chatId);
            aiTraceRecorder.record(traceId, chatId, userId, "cache-rule", type, TokenUsage.EMPTY, cost(start), true,
                    "ANSWER_CACHE_HIT");
        } catch (RuntimeException e) {
            log.warn("缓存命中回答落库失败 conversationId={}", chatId, e);
        }
        aiMetrics.chatResult("success");
        chatEventSender.sendMessage(emitter, cached.answer());
        chatEventSender.sendDone(emitter, chatId, traceId);
    }

    private ChatSyncResponse refuseSync(String chatId, Long userId, String traceId, AssistantType type,
                                        String model, TokenUsage usage, long start, String errorCode) {
        String answer = agentAiProperties.getGuard().getRefusalReply();
        chatMessageRepository.save(newMessage(chatId, "assistant", answer, 0));
        aiTraceRecorder.record(traceId, chatId, userId, model, type, usage, cost(start), false, errorCode);
        aiMetrics.chatResult("refused");
        aiMetrics.recordTokens(usage.totalTokens());
        return new ChatSyncResponse(chatId, answer, List.of());
    }

    /** 流式拒答：检索门槛不足时直接推送固定拒答文案，不调用模型 */
    private void refuseStreamChat(SseEmitter emitter, String chatId, Long userId, String traceId, AssistantType type,
                                  String model, String errorCode, long start) {
        String answer = agentAiProperties.getGuard().getRefusalReply();
        aiMetrics.chatResult("refused");
        try {
            chatMessageRepository.save(newMessage(chatId, "assistant", answer, 0));
            aiTraceRecorder.record(traceId, chatId, userId, model, type, TokenUsage.EMPTY, cost(start), false,
                    errorCode);
        } catch (RuntimeException e) {
            // 拒答提示必须送达用户，落库失败只记日志
            log.warn("拒答消息落库失败 conversationId={}", chatId, e);
        }
        chatEventSender.sendMessage(emitter, answer);
        chatEventSender.sendDone(emitter, chatId, traceId);
    }

    /**
     * 本轮裁判证据：规则助手取检索片段；对话/运维助手取本轮工具/MCP 返回。
     * 没有证据的寒暄或纯提示不触发裁判。
     */
    private List<String> evidenceFor(AssistantType type, List<KnowledgeChunk> chunks, AiCallContext context) {
        if (type == AssistantType.RULE) {
            return chunks.stream().map(chunk -> "【" + chunk.title() + "】\n" + chunk.content()).toList();
        }
        if (type == AssistantType.AGENT) {
            List<String> evidence = new ArrayList<>();
            if (chunks != null) {
                evidence.addAll(chunks.stream().
                        map(chunk -> "【规则：" + chunk.title() + "】\n" + chunk.content()).toList());
            }
            if (context != null) {
                evidence.addAll(context.toolEvidence());
            }
            return List.copyOf(evidence);
        }
        return context == null ? List.of() : context.toolEvidence();
    }

    private String judgeMetricResult(JudgeOutcome outcome) {
        if (!outcome.judged()) {
            return "skipped";
        }
        return switch (outcome.verdict()) {
            case SUPPORTED -> "supported";
            case PARTIAL -> "partial";
            case UNSUPPORTED -> "JUDGE_UNSUPPORTED".equals(outcome.reason()) ? "refused" : "failed";
        };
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
     * 模型请求构建：system 提示词按助手类型不同；工具对象按请求创建，并把 userId/chatId/脱敏上下文固化进去。
     * 调用方已保证模型客户端非空；工具回调统一包一层 PII 脱敏适配器。
     */
    private String modelSystemPrompt(AssistantType type, String ruleContext, Long userId, String chatId,
                                     PiiMaskingContext pii) {
        String prompt = AssistantPrompts.systemPrompt(type, ruleContext);
        if (type == AssistantType.RULE) {
            return prompt;
        }
        List<String> preferenceContents = new ArrayList<>();
        if (userId != null) {
            try {
                List<PreferenceResponse> preferences = userPreferenceService.list(userId);
                if (!preferences.isEmpty()) {
                    for (PreferenceResponse preference : preferences) {
                        preferenceContents.add(preference.content());
                    }
                }
            } catch (RuntimeException e) {
                log.warn("读取用户偏好失败，本次忽略偏好 userId={}", userId, e);
            }
        }
        String summary = null;
        if (chatId != null) {
            try {
                summary = sessionSummaryService.find(chatId).orElse(null);
            } catch (RuntimeException e) {
                log.warn("读取会话摘要失败，本次忽略摘要 chatId={}", chatId, e);
            }
        }
        return PromptMemoryEnricher.enrich(type, prompt, preferenceContents, summary, pii);
    }

    private void refreshSummary(String chatId) {
        try {
            sessionSummaryService.refresh(chatId);
        } catch (RuntimeException e) {
            log.warn("刷新会话摘要失败 conversationId={}", chatId, e);
        }
    }

    private ChatClient.ChatClientRequestSpec buildRequestSpec(ChatClient chatClient, AssistantType type,
                                                              String ruleContext, List<ChatMessage> maskedHistory,
                                                              String maskedMessage, Long userId, String chatId,
                                                              AiCallContext callContext, PiiMaskingContext pii) {
        ChatClient.ChatClientRequestSpec spec = chatClient.prompt().
                system(modelSystemPrompt(type, ruleContext, userId, chatId, pii)).
                messages(toSpringAiMessages(maskedHistory)).
                user(maskedMessage).
                toolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY, callContext));
        ToolCallback[] callbacks = chatToolFactory.callbacksFor(type, userId, chatId, pii,
                agentAiProperties.getToolCalling().isAgentWriteEnabled() && agentWriteIntent(maskedMessage));
        if (callbacks.length > 0) {
            spec = spec.toolCallbacks(callbacks);
        }
        return spec;
    }

    /**
     * 统一 AGENT 的写工具额外按意图裁剪：只有当前用户消息明确在发起买票/改签/退票动作时才暴露，
     * 避免规则问答或只读查询把高风险写工具交给模型；确认续跑时始终允许已批准工具的写回调。
     */
    private boolean agentWriteIntent(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        return message.contains("下单") || message.contains("购买") || message.contains("买票")
                || message.contains("购票") || message.contains("改签") || message.contains("退票")
                || message.contains("退掉") || message.contains("退款") || message.contains("提交订单");
    }

    private List<ChatMessage> maskHistory(List<ChatMessage> history, PiiMaskingContext pii) {
        return history.stream().
                map(message -> new ChatMessage(message.id(), message.chatId(), message.role(),
                        pii.mask(message.content()), message.tokenCount(), message.createTime())).
                toList();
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

    private ResolvedModel resolveModel(String requestedModel, String task) {
        String modelId = aiModelRegistry.resolveForTask(task, requestedModel).orElse(aiModelStatus.getModelName());
        return new ResolvedModel(modelId, aiModelRegistry.client(modelId));
    }

    private record ResolvedModel(String modelId, Optional<ChatClient> chatClient) {
    }

    private record OfflineAnswer(String answer, List<String> sources) {
    }

    private record StreamData(AssistantType type, Long userId, String chatId, String traceId,
                              String originalMessage, String ruleContext, List<KnowledgeChunk> citationChunks,
                              List<ChatMessage> maskedHistory, String maskedMessage, PiiMaskingContext pii,
                              List<String> candidates, long startedAt, boolean ragGateAllowed,
                              String effectiveQuery, boolean cacheEligible) {
    }

    private static final class StreamAttempt {

        private final String modelId;

        private final AiCallContext callContext;

        private final PiiMaskingContext.StreamingRestorer restorer;

        private final StringBuilder answer = new StringBuilder();

        /** 模型原始（已脱敏）回答，用占位符形式送给裁判，避免把还原后的 PII 再发给模型 */
        private final StringBuilder rawAnswer = new StringBuilder();

        private volatile boolean emittedAny;

        private volatile ChatResponse pausedResponse;

        private volatile ChatResponse lastResponse;

        private volatile PiiMaskingException piiFailure;

        private StreamAttempt(String modelId, AiCallContext callContext, PiiMaskingContext pii) {
            this.modelId = modelId;
            this.callContext = callContext;
            this.restorer = pii.streamingRestorer();
        }
    }

    private long cost(long start) {
        return System.currentTimeMillis() - start;
    }
}
