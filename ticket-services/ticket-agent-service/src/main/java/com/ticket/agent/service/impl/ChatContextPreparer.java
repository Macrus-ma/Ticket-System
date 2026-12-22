package com.ticket.agent.service.impl;

import com.ticket.agent.ai.AiCallContext;
import com.ticket.agent.ai.AiModelRegistry;
import com.ticket.agent.ai.AiModelStatus;
import com.ticket.agent.ai.AssistantPrompts;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.dto.ChatRequest;
import com.ticket.agent.entity.ChatMessage;
import com.ticket.agent.entity.ChatSession;
import com.ticket.agent.entity.KnowledgeChunk;
import com.ticket.agent.enums.AssistantType;
import com.ticket.agent.guard.EvidenceGate;
import com.ticket.agent.metrics.AiMetrics;
import com.ticket.agent.pii.PiiMaskingContext;
import com.ticket.agent.rag.HybridRetriever;
import com.ticket.agent.rag.KnowledgeBase;
import com.ticket.agent.rag.KnowledgeVersionManager;
import com.ticket.agent.rag.RagResult;
import com.ticket.agent.repository.ChatMessageRepository;
import com.ticket.agent.repository.ChatSessionRepository;
import com.ticket.agent.service.UserPreferenceService;
import com.ticket.agent.vo.PreferenceResponse;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
@RequiredArgsConstructor
class ChatContextPreparer {

    private static final Logger log = LoggerFactory.getLogger(ChatContextPreparer.class);

    private static final int MAX_HISTORY_LIMIT = 50;

    private static final int TITLE_MAX_LENGTH = 30;

    private final ChatSessionRepository chatSessionRepository;

    private final ChatMessageRepository chatMessageRepository;

    private final KnowledgeBase knowledgeBase;

    private final HybridRetriever hybridRetriever;

    private final AiModelStatus aiModelStatus;

    private final AiModelRegistry aiModelRegistry;

    private final AgentAiProperties agentAiProperties;

    private final GuardrailService guardrailService;

    private final QueryRewriter queryRewriter;

    private final AiMetrics aiMetrics;

    private final ChatToolFactory chatToolFactory;

    private final EvidenceGate evidenceGate;

    private final AiBudgetService aiBudgetService;

    private final KnowledgeVersionManager knowledgeVersionManager;

    private final UserPreferenceService userPreferenceService;

    private final SessionSummaryService sessionSummaryService;

    private final ToolHistoryService toolHistoryService;

    record Turn(String chatId, List<ChatMessage> history) {
    }

    Turn startTurn(ChatRequest request, Long userId, AssistantType type) {
        String chatId = ensureSession(request.chatId(), userId, type, request.message());
        List<ChatMessage> history = chatMessageRepository.listRecent(chatId, maxHistoryMessages());
        chatMessageRepository.save(newMessage(chatId, "user", request.message(), 0));
        return new Turn(chatId, history);
    }

    record Retrieval(String query, List<KnowledgeChunk> chunks, String context,
                     boolean allowed, String rejection, String offlineModel) {
    }

    Retrieval retrieve(AssistantType type, String message, Turn turn, String traceId, ResolvedModel model) {
        if (type != AssistantType.RULE && type != AssistantType.AGENT) {
            return new Retrieval(null, List.of(), null, true, null, null);
        }
        String query = rewriteQuery(type, message, turn, traceId);
        RagResult result = hybridRetriever.retrieve(query);
        List<KnowledgeChunk> chunks = result.knowledgeChunks();
        EvidenceGate.GateResult gate = evidenceGate.evaluate(result);
        if (type == AssistantType.RULE && !gate.allowed()) {
            aiMetrics.answerGuard(type, "retrieval", "refused");
            return new Retrieval(query, chunks, null, false, "RAG_EVIDENCE_" + gate.reason(), null);
        }
        aiMetrics.answerGuard(type, "retrieval", gate.allowed() ? "pass" : "agent-defer");
        if (type == AssistantType.RULE && model.chatClient().isEmpty()) {
            return new Retrieval(query, chunks, null, true, null, "rag-" + result.mode().name().toLowerCase());
        }
        // AGENT 可以继续使用工具取证，但不能把弱检索结果交给模型。
        String context = gate.allowed() ? knowledgeBase.formatContext(chunks) : null;
        return new Retrieval(query, chunks, context, gate.allowed(), null, null);
    }

    String rewriteQuery(AssistantType type, String message, Turn turn, String traceId) {
        if (type != AssistantType.RULE && type != AssistantType.AGENT) {
            return message;
        }
        return rewriteRuleQuery(message, turn.history(), turn.chatId(), traceId);
    }

    AiBudgetService.BudgetDecision checkBudget(Long userId, String chatId) {
        AiBudgetService.BudgetDecision decision = aiBudgetService.check(userId, chatId);
        if (decision.warning() && !decision.exhausted()) {
            aiMetrics.budgetEvent("token", "warning");
            log.warn("AI 用量接近预算上限 userId={} chatId={} userUsed={}/{} sessionUsed={}/{}",
                    userId, chatId, decision.userUsed(), decision.userLimit(),
                    decision.sessionUsed(), decision.sessionLimit());
        }
        return decision;
    }

    String knowledgeVersionId() {
        try {
            return String.valueOf(knowledgeVersionManager.current().versionId());
        } catch (RuntimeException e) {
            log.warn("读取知识库版本失败，答案缓存跳过版本精确匹配", e);
            return "unknown";
        }
    }

    OfflineAnswer offlineRuleAnswer(String message, List<ChatMessage> history, String chatId,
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

    String modelSystemPrompt(AssistantType type, String ruleContext, Long userId, String chatId,
                             PiiMaskingContext pii, String traceId) {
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
        String enriched = PromptMemoryEnricher.enrich(type, prompt, preferenceContents, summary, pii);
        String toolHistoryIndex = toolHistoryService.formatIndex(userId, chatId, traceId, type);
        if (!StringUtils.hasText(toolHistoryIndex)) {
            return enriched;
        }
        return enriched + "\n\n【历史工具结果索引】\n"
                + "以下是此前轮次的脱敏工具结果索引；需要详情时调用 getToolResultDetail(handle)，不要猜测省略内容。\n"
                + toolHistoryIndex;
    }

    ChatClient.ChatClientRequestSpec buildRequestSpec(ChatClient chatClient, AssistantType type,
                                                              String ruleContext, List<ChatMessage> maskedHistory,
                                                              String maskedMessage, Long userId, String chatId,
                                                              AiCallContext callContext, PiiMaskingContext pii) {
        ChatClient.ChatClientRequestSpec spec = chatClient.prompt().
                system(modelSystemPrompt(type, ruleContext, userId, chatId, pii, callContext.traceId())).
                messages(toSpringAiMessages(maskedHistory)).
                user(maskedMessage).
                toolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY, callContext));
        ToolCallback[] callbacks = chatToolFactory.callbacksFor(type, userId, chatId, pii,
                agentAiProperties.getToolCalling().isAgentWriteEnabled() && agentWriteIntent(maskedMessage),
                callContext);
        if (callbacks.length > 0) {
            spec = spec.toolCallbacks(callbacks);
        }
        return spec;
    }

    List<ChatMessage> maskHistory(List<ChatMessage> history, PiiMaskingContext pii) {
        return history.stream().
                map(message -> new ChatMessage(message.id(), message.chatId(), message.role(),
                        pii.mask(message.content()), message.tokenCount(), message.createTime())).
                toList();
    }

    static ChatMessage newMessage(String chatId, String role, String content, int tokenCount) {
        return new ChatMessage(SnowflakeIdGenerator.getInstance().nextId(), chatId, role, content, tokenCount, null);
    }

    ResolvedModel resolveModel(String requestedModel, String task) {
        String modelId = aiModelRegistry.resolveForTask(task, requestedModel).orElse(aiModelStatus.getModelName());
        return new ResolvedModel(modelId, aiModelRegistry.client(modelId));
    }

    record ResolvedModel(String modelId, Optional<ChatClient> chatClient) {
    }

    record OfflineAnswer(String answer, List<String> sources) {
    }

    private String rewriteRuleQuery(String message, List<ChatMessage> history, String chatId, String traceId) {
        String rewritten = queryRewriter.rewrite(message, history);
        if (!rewritten.equals(message)) {
            log.info("规则助手查询改写 conversationId={} traceId={} original={} rewritten={}",
                    chatId, traceId, guardrailService.maskPii(message), guardrailService.maskPii(rewritten));
        }
        return rewritten;
    }

    // 只有明确的写入意图才向模型提供下单和退改签工具。
    private boolean agentWriteIntent(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        return message.contains("下单") || message.contains("购买") || message.contains("买票")
                || message.contains("购票") || message.contains("改签") || message.contains("退票")
                || message.contains("退掉") || message.contains("退款") || message.contains("提交订单");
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

    private String buildTitle(String message) {
        String title = Objects.toString(message, "").replaceAll("\\s+", " ").trim();
        return title.length() <= TITLE_MAX_LENGTH ? title : title.substring(0, TITLE_MAX_LENGTH);
    }

    private int maxHistoryMessages() {
        return Math.max(0, Math.min(agentAiProperties.getMaxHistoryMessages(), MAX_HISTORY_LIMIT));
    }

    static long cost(long start) {
        return System.currentTimeMillis() - start;
    }
}
