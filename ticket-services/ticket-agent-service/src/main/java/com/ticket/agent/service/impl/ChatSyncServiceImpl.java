package com.ticket.agent.service.impl;

import com.ticket.agent.ai.AiCallContext;
import com.ticket.agent.ai.AiModelRegistry;
import com.ticket.agent.ai.AiModelStatus;
import com.ticket.agent.ai.ModelCircuitBreaker;
import com.ticket.agent.ai.ModelCircuitBreakerRegistry;
import com.ticket.agent.ai.ModelErrorClassifier;
import com.ticket.agent.config.AgentAiProperties;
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
import com.ticket.agent.service.ChatSyncService;
import com.ticket.agent.service.impl.ChatContextPreparer.OfflineAnswer;
import com.ticket.agent.service.impl.ChatContextPreparer.ResolvedModel;
import com.ticket.agent.vo.ChatSyncResponse;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.stereotype.Service;

import static com.ticket.agent.service.impl.ChatContextPreparer.cost;
import static com.ticket.agent.service.impl.ChatContextPreparer.newMessage;

@Service
@RequiredArgsConstructor
public class ChatSyncServiceImpl implements ChatSyncService {

    private static final Logger log = LoggerFactory.getLogger(ChatSyncServiceImpl.class);

    private static final String CIRCUIT_OPEN_ANSWER =
            "AI 助手暂时不可用（连续调用失败已触发熔断保护），请稍后重试；规则类问题可先查看平台官方规则说明。";

    private static final String PII_FAILED_MESSAGE = "隐私保护处理失败，已取消本次模型调用，请稍后重试。";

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

    private final AiRateLimitService aiRateLimitService;

    private final AnswerCacheService answerCacheService;

    private final ChatContextPreparer preparer;

    private final ChatAnswerFinalizer finalizer;

    @Override
    public ChatSyncResponse syncChat(ChatRequest request, Long userId, String traceId) {
        long start = System.currentTimeMillis();
        AssistantType type = AssistantType.fromCode(request.type());
        var turn = preparer.startTurn(request, userId, type);
        String chatId = turn.chatId();
        List<ChatMessage> history = turn.history();

        GuardrailService.Verdict verdict = guardrailService.inspect(request.message());
        if (verdict.blocked()) {
            return blockSyncChat(chatId, userId, traceId, type, verdict, start);
        }
        if (!aiRateLimitService.tryAcquire(userId)) {
            return rateLimitedSync(chatId, userId, traceId, type, start);
        }

        ResolvedModel resolved = preparer.resolveModel(request.model(), type.getCode());
        String earlyQuery = preparer.rewriteQuery(type, request.message(), turn, traceId);
        boolean cacheEligible = type == AssistantType.RULE
                && resolved.chatClient().isPresent()
                && RuleAnswerCachePolicy.isEligible(history, request.message(), earlyQuery)
                && !PiiMaskingContext.containsSensitive(earlyQuery);
        if (cacheEligible) {
            Optional<AnswerCacheService.CachedAnswer> cached = answerCacheService.get(
                    earlyQuery, resolved.modelId(), preparer.knowledgeVersionId());
            if (cached.isPresent()) {
                return cacheHitSync(chatId, userId, traceId, type, cached.get(), start);
            }
        }
        var retrieval = preparer.retrieve(type, request.message(), turn, traceId, resolved);
        if (retrieval.rejection() != null) {
            return refuseSync(chatId, userId, traceId, type, "rag-guard", TokenUsage.EMPTY, start,
                    retrieval.rejection());
        }
        List<KnowledgeChunk> citationChunks = retrieval.chunks();
        if (retrieval.offlineModel() != null) {
            String offlineAnswer = knowledgeBase.formatOfflineAnswer(request.message(), citationChunks);
            String answer = CitationFormatter.appendSources(offlineAnswer, citationChunks);
            chatMessageRepository.save(newMessage(chatId, "assistant", answer, 0));
            aiTraceRecorder.record(traceId, chatId, userId, retrieval.offlineModel(),
                    type, TokenUsage.EMPTY, cost(start), true, "");
            aiMetrics.chatResult("success");
            return new ChatSyncResponse(chatId, answer, CitationFormatter.sources(citationChunks));
        }
        String ruleContext = retrieval.context();
        String effectiveQuery = retrieval.query();
        boolean ragGateAllowed = retrieval.allowed();
        AiBudgetService.BudgetDecision budget = preparer.checkBudget(userId, chatId);
        if (budget.exhausted()) {
            return budgetDegradeSync(chatId, userId, traceId, type, request.message(), history,
                    citationChunks, start);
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
            maskedHistory = preparer.maskHistory(history, pii);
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
                response = preparer.buildRequestSpec(client.get(), type, ruleContext, maskedHistory, maskedMessage,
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
                String raw = ChatResponseReader.extractText(response);
                var reviewed = finalizer.review(callContext, maskedMessage, raw, pii.restore(raw),
                        response, citationChunks, ragGateAllowed);
                String text = finalizer.recordAnswer(callContext, reviewed, start, cacheEligible ? effectiveQuery : null);
                return new ChatSyncResponse(chatId, text, CitationFormatter.sources(reviewed.sources()));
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

    private ChatSyncResponse rateLimitedSync(String chatId, Long userId, String traceId, AssistantType type,
                                             long start) {
        chatMessageRepository.save(newMessage(chatId, "assistant", RATE_LIMITED_MESSAGE, 0));
        aiTraceRecorder.record(traceId, chatId, userId, "rate-limit", type, TokenUsage.EMPTY, cost(start), false,
                "AI_RATE_LIMITED");
        aiMetrics.chatResult("blocked");
        return new ChatSyncResponse(chatId, RATE_LIMITED_MESSAGE, List.of());
    }

    private ChatSyncResponse budgetDegradeSync(String chatId, Long userId, String traceId, AssistantType type,
                                               String message, List<ChatMessage> history,
                                               List<KnowledgeChunk> citationChunks, long start) {
        OfflineAnswer offline = preparer.offlineRuleAnswer(message, history, chatId, traceId, citationChunks);
        chatMessageRepository.save(newMessage(chatId, "assistant", offline.answer(), 0));
        finalizer.refreshSummary(chatId);
        aiTraceRecorder.record(traceId, chatId, userId, "budget-rule", type, TokenUsage.EMPTY, cost(start), true,
                "BUDGET_EXHAUSTED");
        aiMetrics.budgetEvent("token", "exhausted");
        aiMetrics.chatResult("success");
        log.warn("AI 预算耗尽，降级规则离线回答 conversationId={} type={}", chatId, type.getCode());
        return new ChatSyncResponse(chatId, offline.answer(), offline.sources());
    }

    private ChatSyncResponse cacheHitSync(String chatId, Long userId, String traceId, AssistantType type,
                                          AnswerCacheService.CachedAnswer cached, long start) {
        chatMessageRepository.save(newMessage(chatId, "assistant", cached.answer(), 0));
        finalizer.refreshSummary(chatId);
        aiTraceRecorder.record(traceId, chatId, userId, "cache-rule", type, TokenUsage.EMPTY, cost(start), true,
                "ANSWER_CACHE_HIT");
        aiMetrics.chatResult("success");
        return new ChatSyncResponse(chatId, cached.answer(), cached.sources());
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
}
