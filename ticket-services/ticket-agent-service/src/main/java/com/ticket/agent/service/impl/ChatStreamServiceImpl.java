package com.ticket.agent.service.impl;

import com.ticket.agent.ai.AiCallContext;
import com.ticket.agent.ai.AiModelRegistry;
import com.ticket.agent.ai.AiModelStatus;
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
import com.ticket.agent.entity.KnowledgeChunk;
import com.ticket.agent.enums.AssistantType;
import com.ticket.agent.metrics.AiMetrics;
import com.ticket.agent.pii.PiiMaskingContext;
import com.ticket.agent.pii.PiiMaskingException;
import com.ticket.agent.rag.KnowledgeBase;
import com.ticket.agent.repository.ChatMessageRepository;
import com.ticket.agent.service.ChatStreamService;
import com.ticket.agent.service.impl.ChatContextPreparer.OfflineAnswer;
import com.ticket.agent.service.impl.ChatContextPreparer.ResolvedModel;
import com.ticket.common.core.exception.BusinessException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static com.ticket.agent.service.impl.ChatContextPreparer.cost;
import static com.ticket.agent.service.impl.ChatContextPreparer.newMessage;

@Service
public class ChatStreamServiceImpl implements ChatStreamService {

    private static final Logger log = LoggerFactory.getLogger(ChatStreamServiceImpl.class);

    private static final long SSE_TIMEOUT_MS = 180_000L;

    private static final String CIRCUIT_OPEN_ANSWER =
            "AI 助手暂时不可用（连续调用失败已触发熔断保护），请稍后重试；规则类问题可先查看平台官方规则说明。";

    private static final String PII_FAILED_MESSAGE = "隐私保护处理失败，已取消本次模型调用，请稍后重试。";

    private static final String CONFIRMATION_PREVIEW_FAILED = "无法发起操作确认：%s。请补充或修正信息后重试。";

    private static final String RATE_LIMITED_MESSAGE = "AI 请求过于频繁，请稍后再试。";

    private final ChatMessageRepository chatMessageRepository;

    private final KnowledgeBase knowledgeBase;

    private final AiModelStatus aiModelStatus;

    private final AiModelRegistry aiModelRegistry;

    private final AgentAiProperties agentAiProperties;

    private final AiTraceRecorder aiTraceRecorder;

    private final GuardrailService guardrailService;

    private final ModelCircuitBreakerRegistry modelCircuitBreakerRegistry;

    private final AiMetrics aiMetrics;

    private final ChatConfirmationSupport chatConfirmationSupport;

    private final ChatEventSender chatEventSender;

    private final ExecutorService agentChatExecutor;

    private final ConfirmationStore confirmationStore;

    private final AiBudgetService aiBudgetService;

    private final AiRateLimitService aiRateLimitService;

    private final AnswerCacheService answerCacheService;

    private final ChatContextPreparer preparer;

    private final ChatAnswerFinalizer finalizer;

    public ChatStreamServiceImpl(
            ChatMessageRepository chatMessageRepository,
            KnowledgeBase knowledgeBase,
            AiModelStatus aiModelStatus,
            AiModelRegistry aiModelRegistry,
            AgentAiProperties agentAiProperties,
            AiTraceRecorder aiTraceRecorder,
            GuardrailService guardrailService,
            ModelCircuitBreakerRegistry modelCircuitBreakerRegistry,
            AiMetrics aiMetrics,
            ChatConfirmationSupport chatConfirmationSupport,
            ChatEventSender chatEventSender,
            @Qualifier("agentChatExecutor") ExecutorService agentChatExecutor,
            ConfirmationStore confirmationStore,
            AiBudgetService aiBudgetService,
            AiRateLimitService aiRateLimitService,
            AnswerCacheService answerCacheService,
            ChatContextPreparer preparer,
            ChatAnswerFinalizer finalizer) {
        this.chatMessageRepository = chatMessageRepository;
        this.knowledgeBase = knowledgeBase;
        this.aiModelStatus = aiModelStatus;
        this.aiModelRegistry = aiModelRegistry;
        this.agentAiProperties = agentAiProperties;
        this.aiTraceRecorder = aiTraceRecorder;
        this.guardrailService = guardrailService;
        this.modelCircuitBreakerRegistry = modelCircuitBreakerRegistry;
        this.aiMetrics = aiMetrics;
        this.chatConfirmationSupport = chatConfirmationSupport;
        this.chatEventSender = chatEventSender;
        this.agentChatExecutor = agentChatExecutor;
        this.confirmationStore = confirmationStore;
        this.aiBudgetService = aiBudgetService;
        this.aiRateLimitService = aiRateLimitService;
        this.answerCacheService = answerCacheService;
        this.preparer = preparer;
        this.finalizer = finalizer;
    }

    @Override
    public SseEmitter streamChat(ChatRequest request, Long userId, String traceId) {
        AssistantType type = AssistantType.fromCode(request.type());
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        agentChatExecutor.execute(() -> doStreamChat(emitter, request, type, userId, traceId));
        return emitter;
    }

    private void doStreamChat(SseEmitter emitter, ChatRequest request, AssistantType type, Long userId,
                              String traceId) {
        long start = System.currentTimeMillis();
        try {
            var turn = preparer.startTurn(request, userId, type);
            String chatId = turn.chatId();
            List<ChatMessage> history = turn.history();

            GuardrailService.Verdict verdict = guardrailService.inspect(request.message());
            if (verdict.blocked()) {
                blockStreamChat(emitter, chatId, userId, traceId, type, verdict, start);
                return;
            }
            if (!aiRateLimitService.tryAcquire(userId)) {
                rateLimitedStream(emitter, chatId, userId, traceId, type, start);
                return;
            }

            final ResolvedModel resolved = preparer.resolveModel(request.model(), type.getCode());
            String earlyQuery = preparer.rewriteQuery(type, request.message(), turn, traceId);
            boolean cacheEligible = type == AssistantType.RULE
                    && resolved.chatClient().isPresent()
                    && RuleAnswerCachePolicy.isEligible(history, request.message(), earlyQuery)
                    && !PiiMaskingContext.containsSensitive(earlyQuery);
            if (cacheEligible) {
                Optional<AnswerCacheService.CachedAnswer> cached = answerCacheService.get(
                        earlyQuery, resolved.modelId(), preparer.knowledgeVersionId());
                if (cached.isPresent()) {
                    cacheHitStream(emitter, chatId, userId, traceId, type, cached.get(), start);
                    return;
                }
            }
            if (type == AssistantType.RULE) {
                chatEventSender.sendProgress(emitter, "retrieval", "正在检索官方规则");
            } else if (type == AssistantType.AGENT) {
                chatEventSender.sendProgress(emitter, "retrieval", "正在检索规则与票务信息");
            }

            var retrieval = preparer.retrieve(type, request.message(), turn, traceId, resolved);
            if (retrieval.rejection() != null) {
                refuseStreamChat(emitter, chatId, userId, traceId, type, "rag-guard",
                        retrieval.rejection(), start);
                return;
            }
            List<KnowledgeChunk> citationChunks = retrieval.chunks();
            if (retrieval.offlineModel() != null) {
                String offlineAnswer = knowledgeBase.formatOfflineAnswer(request.message(), citationChunks);
                chatMessageRepository.save(newMessage(chatId, "assistant",
                        CitationFormatter.appendSources(offlineAnswer, citationChunks), 0));
                aiTraceRecorder.record(traceId, chatId, userId, retrieval.offlineModel(),
                        type, TokenUsage.EMPTY, cost(start), true, "");
                aiMetrics.chatResult("success");
                chatEventSender.sendMessage(emitter, offlineAnswer);
                chatEventSender.sendCitation(emitter, citationChunks);
                chatEventSender.sendDone(emitter, chatId, traceId);
                return;
            }
            String ruleContext = retrieval.context();
            String effectiveQuery = retrieval.query();
            boolean ragGateAllowed = retrieval.allowed();
            AiBudgetService.BudgetDecision budget = preparer.checkBudget(userId, chatId);
            if (budget.exhausted()) {
                budgetDegradeStream(emitter, chatId, userId, traceId, type, request.message(), history,
                        citationChunks, start);
                return;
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
                maskedHistory = preparer.maskHistory(history, pii);
            } catch (PiiMaskingException e) {
                handleStreamPiiSetupFailure(emitter, chatId, userId, traceId, type, start, e);
                return;
            }

            StreamData data = new StreamData(type, userId, chatId, traceId, request.message(), ruleContext,
                    citationChunks, maskedHistory, maskedMessage, pii,
                    aiModelRegistry.fallbackCandidates(resolved.modelId(), type.getCode()), start, ragGateAllowed,
                    effectiveQuery, cacheEligible);
            if (type == AssistantType.AGENT) {
                chatEventSender.sendProgress(emitter, "tool_generation", "正在调用票务工具并生成回答");
            } else {
                chatEventSender.sendProgress(emitter, "generation", "正在生成回答");
            }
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

    // 已输出内容或工具已产生副作用后不可切换模型，否则可能重复执行写入。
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
                spec = preparer.buildRequestSpec(client.get(), data.type(), data.ruleContext(), data.maskedHistory(),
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
            answer = attempt.answer.toString();
        } catch (PiiMaskingException e) {
            handlePiiStreamFailure(emitter, data, e);
            return;
        }
        chatEventSender.sendProgress(emitter, "judgment", "正在核验回答依据");
        var reviewed = finalizer.review(attempt.callContext, data.maskedMessage(), attempt.rawAnswer.toString(),
                answer, attempt.lastResponse, data.citationChunks(), data.ragGateAllowed());
        try {
            chatEventSender.sendMessage(emitter, reviewed.text());
            finalizer.recordAnswer(attempt.callContext, reviewed, data.startedAt(),
                    data.cacheEligible() ? data.effectiveQuery() : null);
            chatEventSender.sendCitation(emitter, reviewed.sources());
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
                items.add(chatConfirmationSupport.buildConfirmationItem(key, calls.get(index), data.userId(), data.chatId()));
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
                attempt.modelId, preparer.modelSystemPrompt(data.type(), data.ruleContext(), data.userId(), data.chatId(),
                        data.pii(), data.traceId()),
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
        String summary = chatConfirmationSupport.summarizeConfirmation(items, expiresAt);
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
        chatEventSender.sendConfirmationEvent(emitter, chatConfirmationSupport.confirmationEventPayload(confirmationId, expiresAt, items));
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

    private void budgetDegradeStream(SseEmitter emitter, String chatId, Long userId, String traceId,
                                     AssistantType type, String message, List<ChatMessage> history,
                                     List<KnowledgeChunk> citationChunks, long start) {
        OfflineAnswer offline = preparer.offlineRuleAnswer(message, history, chatId, traceId, citationChunks);
        try {
            chatMessageRepository.save(newMessage(chatId, "assistant", offline.answer(), 0));
            finalizer.refreshSummary(chatId);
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

    private void cacheHitStream(SseEmitter emitter, String chatId, Long userId, String traceId, AssistantType type,
                                AnswerCacheService.CachedAnswer cached, long start) {
        try {
            chatMessageRepository.save(newMessage(chatId, "assistant", cached.answer(), 0));
            finalizer.refreshSummary(chatId);
            aiTraceRecorder.record(traceId, chatId, userId, "cache-rule", type, TokenUsage.EMPTY, cost(start), true,
                    "ANSWER_CACHE_HIT");
        } catch (RuntimeException e) {
            log.warn("缓存命中回答落库失败 conversationId={}", chatId, e);
        }
        aiMetrics.chatResult("success");
        chatEventSender.sendMessage(emitter, cached.answer());
        chatEventSender.sendDone(emitter, chatId, traceId);
    }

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
}
