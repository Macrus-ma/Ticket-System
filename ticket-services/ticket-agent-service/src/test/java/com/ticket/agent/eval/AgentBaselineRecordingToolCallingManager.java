package com.ticket.agent.eval;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 评测用工具管理器装饰器：包在 TracingToolCallingManager 外层，记录每次模型请求的工具名与 JSON 参数，
 * 捕获生产确认策略抛出的 ToolCallConfirmationRequiredException，并把对应调用标记为暂停（未执行）。
 */
final class AgentBaselineRecordingToolCallingManager implements ToolCallingManager {

    private final ToolCallingManager delegate;

    private final List<CapturedCall> calls = new ArrayList<>();

    private int tokens;
    private int responses;

    synchronized int responses() {
        return responses;
    }

    synchronized void recordFinalResponse(ChatResponse response) {
        responses++;
        tokens += tokenCount(response);
    }

    AgentBaselineRecordingToolCallingManager(ToolCallingManager delegate) {
        this.delegate = delegate;
    }

    synchronized void reset() {
        calls.clear();
        tokens = 0;
        responses = 0;
    }

    synchronized List<AgentBaselineObservedCall> observedCalls() {
        return calls.stream().
                map(call -> new AgentBaselineObservedCall(call.name, call.arguments, call.paused)).toList();
    }

    synchronized int tokens() {
        return tokens;
    }

    @Override
    public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions options) {
        return delegate.resolveToolDefinitions(options);
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
        List<CapturedCall> roundCalls = capture(chatResponse);
        try {
            return delegate.executeToolCalls(prompt, chatResponse);
        } catch (ToolCallConfirmationRequiredException e) {
            markPaused(roundCalls, e.getToolCallIds());
            throw e;
        }
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse, ToolCallDecisions decisions) {
        List<CapturedCall> roundCalls = capture(chatResponse);
        try {
            return delegate.executeToolCalls(prompt, chatResponse, decisions);
        } catch (ToolCallConfirmationRequiredException e) {
            markPaused(roundCalls, e.getToolCallIds());
            throw e;
        }
    }

    private List<CapturedCall> capture(ChatResponse response) {
        List<CapturedCall> roundCalls = new ArrayList<>();
        synchronized (this) {
            responses++;
            tokens += tokenCount(response);
            if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
                return roundCalls;
            }
            AssistantMessage output = response.getResult().getOutput();
            if (output.getToolCalls() == null) {
                return roundCalls;
            }
            for (AssistantMessage.ToolCall toolCall : output.getToolCalls()) {
                CapturedCall captured = new CapturedCall(toolCall.id(), toolCall.name(), toolCall.arguments());
                calls.add(captured);
                roundCalls.add(captured);
            }
        }
        return roundCalls;
    }

    private synchronized void markPaused(List<CapturedCall> roundCalls, List<String> toolCallIds) {
        if (roundCalls.isEmpty()) {
            return;
        }
        if (toolCallIds == null || toolCallIds.isEmpty()) {
            roundCalls.forEach(call -> call.paused = true);
            return;
        }
        Set<String> awaitingIds = new HashSet<>(toolCallIds);
        boolean matched = false;
        for (CapturedCall call : roundCalls) {
            if (call.id != null && awaitingIds.contains(call.id)) {
                call.paused = true;
                matched = true;
            }
        }
        // 异常携带的标识与调用 id 口径不一致时保守地把本轮全部调用视为未执行
        if (!matched) {
            roundCalls.forEach(call -> call.paused = true);
        }
    }

    private int tokenCount(ChatResponse response) {
        if (response == null || response.getMetadata() == null || response.getMetadata().getUsage() == null) {
            return 0;
        }
        Usage usage = response.getMetadata().getUsage();
        Integer total = usage.getTotalTokens();
        if (total != null) {
            return Math.max(0, total);
        }
        int promptTokens = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        int completionTokens = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        return Math.max(0, promptTokens + completionTokens);
    }

    private static final class CapturedCall {

        private final String id;

        private final String name;

        private final String arguments;

        private volatile boolean paused;

        private CapturedCall(String id, String name, String arguments) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.arguments = arguments == null ? "" : arguments;
        }
    }
}
