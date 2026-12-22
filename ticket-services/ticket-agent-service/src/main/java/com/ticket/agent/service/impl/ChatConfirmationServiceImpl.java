package com.ticket.agent.service.impl;

import com.ticket.agent.ai.AiCallContext;
import com.ticket.agent.ai.AiModelRegistry;
import com.ticket.agent.ai.AiModelStatus;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.confirmation.ConfirmationItem;
import com.ticket.agent.confirmation.ConfirmationMessage;
import com.ticket.agent.confirmation.ConfirmationRecord;
import com.ticket.agent.confirmation.ConfirmationStore;
import com.ticket.agent.confirmation.ConfirmationUnavailableException;
import com.ticket.agent.dto.TokenUsage;
import com.ticket.agent.enums.AssistantType;
import com.ticket.agent.metrics.AiMetrics;
import com.ticket.agent.pii.PiiMaskingContext;
import com.ticket.agent.pii.PiiMaskingException;
import com.ticket.agent.repository.ChatMessageRepository;
import com.ticket.agent.service.ChatConfirmationService;
import com.ticket.agent.tool.ToolAuditRecorder;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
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

import static com.ticket.agent.service.impl.ChatContextPreparer.cost;
import static com.ticket.agent.service.impl.ChatContextPreparer.newMessage;

@Service
public class ChatConfirmationServiceImpl implements ChatConfirmationService {

    private static final Logger log = LoggerFactory.getLogger(ChatConfirmationServiceImpl.class);

    private static final long SSE_TIMEOUT_MS = 180_000L;

    private static final String CONFIRMATION_EXPIRED_MESSAGE = "确认单不存在、已过期或已被处理，请重新发起操作。";

    private final ChatMessageRepository chatMessageRepository;

    private final AiModelStatus aiModelStatus;

    private final AiModelRegistry aiModelRegistry;

    private final AgentAiProperties agentAiProperties;

    private final AiTraceRecorder aiTraceRecorder;

    private final AiMetrics aiMetrics;

    private final ChatToolFactory chatToolFactory;

    private final ChatConfirmationSupport chatConfirmationSupport;

    private final ChatEventSender chatEventSender;

    private final ToolAuditRecorder toolAuditRecorder;

    private final ExecutorService agentChatExecutor;

    private final ToolCallingManager toolCallingManager;

    private final ConfirmationStore confirmationStore;

    private final ChatAnswerFinalizer finalizer;

    public ChatConfirmationServiceImpl(
            ChatMessageRepository chatMessageRepository,
            AiModelStatus aiModelStatus,
            AiModelRegistry aiModelRegistry,
            AgentAiProperties agentAiProperties,
            AiTraceRecorder aiTraceRecorder,
            AiMetrics aiMetrics,
            ChatToolFactory chatToolFactory,
            ChatConfirmationSupport chatConfirmationSupport,
            ChatEventSender chatEventSender,
            ToolAuditRecorder toolAuditRecorder,
            @Qualifier("agentChatExecutor") ExecutorService agentChatExecutor,
            ToolCallingManager toolCallingManager,
            ConfirmationStore confirmationStore,
            ChatAnswerFinalizer finalizer) {
        this.chatMessageRepository = chatMessageRepository;
        this.aiModelStatus = aiModelStatus;
        this.aiModelRegistry = aiModelRegistry;
        this.agentAiProperties = agentAiProperties;
        this.aiTraceRecorder = aiTraceRecorder;
        this.aiMetrics = aiMetrics;
        this.chatToolFactory = chatToolFactory;
        this.chatConfirmationSupport = chatConfirmationSupport;
        this.chatEventSender = chatEventSender;
        this.toolAuditRecorder = toolAuditRecorder;
        this.agentChatExecutor = agentChatExecutor;
        this.toolCallingManager = toolCallingManager;
        this.confirmationStore = confirmationStore;
        this.finalizer = finalizer;
    }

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

    // 确认单已原子消费。重建消息后仍需复核工具预览，再按一次性决定执行。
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
            ToolCallback[] callbacks = chatToolFactory.callbacksFor(type, record.userId(), record.chatId(),
                    pii, true, callContext);
            ChatOptions options = DefaultToolCallingChatOptions.builder().
                    toolCallbacks(callbacks).
                    toolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY, callContext)).
                    build();
            Prompt toolPrompt = new Prompt(messages, options);
            chatConfirmationSupport.revalidateApprovedWriteTools(record);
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
        chatEventSender.sendProgress(emitter, type == AssistantType.AGENT ? "tool_generation" : "generation",
                type == AssistantType.AGENT ? "正在继续执行并生成回答" : "正在生成回答");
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
                        chatEventSender.sendProgress(emitter, "judgment", "正在核验回答依据");
                        var reviewed = finalizer.review(callContext, record.userMessage(), rawAnswer.toString(),
                                answer.toString(), lastResponse.get(), List.of(), true);
                        chatEventSender.sendMessage(emitter, reviewed.text());
                        finalizer.recordAnswer(callContext, reviewed, start, null);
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
}
