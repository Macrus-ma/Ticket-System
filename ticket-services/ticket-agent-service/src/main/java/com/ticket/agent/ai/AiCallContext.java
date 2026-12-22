package com.ticket.agent.ai;

import com.ticket.agent.dto.TokenUsage;
import com.ticket.agent.enums.AssistantType;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 单次模型调用尝试的上下文：轮次计数、工具执行标记与链路信息。
 * <p>
 * 通过 {@link ToolCallingChatOptions#getToolContext()} 传入 Spring AI 的工具调用链路，
 * 由内层轮次顾问和工具管理器读取；这样并发请求之间互不干扰，也不依赖线程本地变量（流式调用会切换线程）。
 * 每次换一个候选模型都会创建新的上下文，避免主模型未执行任何工具时的失败占用备用模型的轮次预算。
 * </p>
 */
public final class AiCallContext {

    public static final String TOOL_CONTEXT_KEY = "ticket.ai.callContext";

    private final Long userId;

    private final String chatId;

    private final String traceId;

    private final AssistantType type;

    private final String modelId;

    private final int maxRounds;

    private final AtomicInteger modelRounds = new AtomicInteger();

    private final AtomicInteger toolRounds = new AtomicInteger();

    private final java.util.Set<String> toolNames = ConcurrentHashMap.newKeySet();

    /** 本轮工具/MCP 返回的证据文本，去重保序，供生成后裁判校验 */
    private final Set<String> toolEvidence = Collections.synchronizedSet(new LinkedHashSet<>());

    /** 本轮工具返回的结构化观测，供回答证据一致性校验使用 */
    private final List<ToolObservation> toolObservations = new CopyOnWriteArrayList<>();

    /** 单次模型调用内只读工具结果，用于重复调用复用；写操作后清空 */
    private final java.util.Map<String, String> readToolResults = new ConcurrentHashMap<>();

    private volatile boolean toolsExecuted;

    private final AtomicInteger promptTokens = new AtomicInteger();

    private final AtomicInteger completionTokens = new AtomicInteger();

    private final AtomicInteger totalTokens = new AtomicInteger();

    public AiCallContext(Long userId, String chatId, String traceId, AssistantType type, String modelId, int maxRounds) {
        this.userId = userId;
        this.chatId = chatId;
        this.traceId = traceId;
        this.type = type;
        this.modelId = modelId;
        this.maxRounds = Math.max(1, maxRounds);
    }

    public static AiCallContext from(ChatClientRequest request) {
        return request == null || request.prompt() == null ? null : from(request.prompt());
    }

    public static AiCallContext from(Prompt prompt) {
        if (prompt == null || !(prompt.getOptions() instanceof ToolCallingChatOptions options)) {
            return null;
        }
        java.util.Map<String, Object> toolContext = options.getToolContext();
        if (toolContext == null) {
            return null;
        }
        Object value = toolContext.get(TOOL_CONTEXT_KEY);
        return value instanceof AiCallContext context ? context : null;
    }

    public static AiCallContext from(ToolContext toolContext) {
        if (toolContext == null || toolContext.getContext() == null) {
            return null;
        }
        Object value = toolContext.getContext().get(TOOL_CONTEXT_KEY);
        return value instanceof AiCallContext context ? context : null;
    }

    /** 返回本次模型调用的轮次（从 1 开始）。 */
    public int beginModelRound() {
        return modelRounds.incrementAndGet();
    }

    /** 续跑确认单时把轮次对齐到暂停前的轮次，续跑后的下一轮模型调用会接着编号。 */
    public void seedModelRound(int round) {
        modelRounds.set(Math.max(0, round));
    }

    public int currentModelRound() {
        return modelRounds.get();
    }

    public void observeToolsExecuted(List<String> executedTools) {
        toolsExecuted = true;
        toolRounds.incrementAndGet();
        if (executedTools != null) {
            toolNames.addAll(executedTools);
        }
    }

    public boolean hadToolExecution() {
        return toolsExecuted;
    }

    public int toolRounds() {
        return toolRounds.get();
    }

    /** 汇总工具轮/裁判等非最终回答轮次的 token，最终回答由调用方另行合并。 */
    public void observeUsage(TokenUsage usage) {
        if (usage == null) {
            return;
        }
        promptTokens.addAndGet(Math.max(0, usage.promptTokens()));
        completionTokens.addAndGet(Math.max(0, usage.completionTokens()));
        totalTokens.addAndGet(Math.max(0, usage.totalTokens() > 0
                ? usage.totalTokens() : usage.promptTokens() + usage.completionTokens()));
    }

    public TokenUsage accumulatedUsage() {
        return new TokenUsage(promptTokens.get(), completionTokens.get(), totalTokens.get());
    }

    public java.util.Set<String> allToolNames() {
        return java.util.Set.copyOf(toolNames);
    }

    /** 记录工具返回文本证据（过长截断，避免日志类工具结果撑爆裁判提示词） */
    public void observeToolEvidence(List<String> evidence) {
        if (evidence == null) {
            return;
        }
        for (String item : evidence) {
            if (item == null || item.isBlank()) {
                continue;
            }
            String normalized = item.length() > 4000 ? item.substring(0, 4000) + "…" : item;
            toolEvidence.add(normalized);
        }
    }

    public List<String> toolEvidence() {
        synchronized (toolEvidence) {
            return List.copyOf(new ArrayList<>(toolEvidence));
        }
    }

    /** 记录工具返回的结构化观测，忽略 null 列表与 null 元素；并发写入安全 */
    public void observeToolObservations(List<ToolObservation> observations) {
        if (observations == null) {
            return;
        }
        for (ToolObservation observation : observations) {
            if (observation != null) {
                toolObservations.add(observation);
            }
        }
    }

    /** 返回当前结构化观测的不可变副本，避免调用方修改内部状态 */
    public List<ToolObservation> toolObservations() {
        return List.copyOf(toolObservations);
    }

    /** 读取或执行只读工具结果；同一上下文中的并重复调用会复用第一次结果。 */
    public String readToolResult(String key, java.util.function.Supplier<String> loader) {
        String cached = readToolResults.get(key);
        if (cached != null) {
            return cached;
        }
        return readToolResults.computeIfAbsent(key, ignored -> {
            String loaded = loader.get();
            return loaded == null ? "" : loaded;
        });
    }

    public void clearReadToolResults() {
        readToolResults.clear();
    }

    public Long userId() {
        return userId;
    }

    public String chatId() {
        return chatId;
    }

    public String traceId() {
        return traceId;
    }

    public AssistantType type() {
        return type;
    }

    public String modelId() {
        return modelId;
    }

    public int maxRounds() {
        return maxRounds;
    }
}
