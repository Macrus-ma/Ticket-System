package com.ticket.agent.ai;

import com.ticket.agent.dto.TokenUsage;
import com.ticket.agent.service.impl.AiRoundRecorder;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.List;
import java.util.Set;

/**
 * 工具调用管理器装饰器：不改 Spring AI 的工具执行/确认逻辑，只在每轮工具执行前后记录耗时与 token。
 * 轮次上限由内层顾问在模型调用前剥离工具实现，因此这里把总调用/单工具上限关闭，避免两套预算互相干扰。
 */
public class TracingToolCallingManager implements ToolCallingManager {

    private static final Set<String> WRITE_TOOL_NAMES = Set.of("createOrder", "refundTicket", "changeTicket");

    private final ToolCallingManager delegate;

    private final AiRoundRecorder recorder;

    public TracingToolCallingManager(ToolCallingManager delegate, AiRoundRecorder recorder) {
        this.delegate = delegate;
        this.recorder = recorder;
    }

    @Override
    public List<ToolDefinition> resolveToolDefinitions(org.springframework.ai.model.tool.ToolCallingChatOptions options) {
        return delegate.resolveToolDefinitions(options);
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
        return execute(prompt, chatResponse, null);
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse, ToolCallDecisions decisions) {
        return execute(prompt, chatResponse, decisions);
    }

    private ToolExecutionResult execute(Prompt prompt, ChatResponse chatResponse, ToolCallDecisions decisions) {
        AiCallContext context = AiCallContext.from(prompt);
        long start = System.currentTimeMillis();
        List<String> tools = toolNames(chatResponse);
        int round = context == null ? 0 : context.currentModelRound();
        boolean writeToolRound = tools.stream().anyMatch(WRITE_TOOL_NAMES::contains);
        if (context != null && writeToolRound) {
            context.clearReadToolResults();
        }
        try {
            ToolExecutionResult result = decisions == null
                    ? delegate.executeToolCalls(prompt, chatResponse)
                    : delegate.executeToolCalls(prompt, chatResponse, decisions);
            if (context != null) {
                context.observeToolsExecuted(tools);
                context.observeToolEvidence(toolResponses(result));
                context.observeToolObservations(toolObservations(result));
                TokenUsage usage = usage(chatResponse);
                context.observeUsage(usage);
                recorder.recordToolRound(context, round, System.currentTimeMillis() - start,
                        usage.totalTokens(), tools, "成功");
                if (writeToolRound) {
                    context.clearReadToolResults();
                }
            }
            return result;
        } catch (ToolCallConfirmationRequiredException e) {
            if (context != null) {
                TokenUsage usage = usage(chatResponse);
                context.observeUsage(usage);
                recorder.recordToolRound(context, round, System.currentTimeMillis() - start,
                        usage.totalTokens(), tools, "等待用户确认");
            }
            throw e;
        } catch (ToolCallLimitExceededException e) {
            if (context != null) {
                recorder.recordToolRound(context, round, System.currentTimeMillis() - start,
                        0, tools, "超过工具调用上限");
            }
            throw e;
        } catch (RuntimeException e) {
            if (context != null) {
                recorder.recordToolRound(context, round, System.currentTimeMillis() - start,
                        0, tools, "失败:" + e.getClass().getSimpleName());
            }
            throw e;
        }
    }

    private List<String> toolNames(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return List.of();
        }
        AssistantMessage output = response.getResult().getOutput();
        return output.getToolCalls() == null ? List.of()
                : output.getToolCalls().stream().map(AssistantMessage.ToolCall::name).distinct().toList();
    }

    /**
     * 收集本轮工具返回文本作为裁判证据。conversationHistory 会包含历史轮次工具结果，
     * AiCallContext 内按文本去重，避免重复证据干扰裁判。
     */
    private List<String> toolResponses(ToolExecutionResult result) {
        if (result == null || result.conversationHistory() == null) {
            return List.of();
        }
        List<String> evidence = new java.util.ArrayList<>();
        for (Message message : result.conversationHistory()) {
            if (!(message instanceof ToolResponseMessage responseMessage)) {
                continue;
            }
            for (ToolResponseMessage.ToolResponse response : responseMessage.getResponses()) {
                String name = response.name() == null ? "tool" : response.name();
                String data = response.responseData() == null ? "" : response.responseData();
                evidence.add("工具 " + name + " 返回：\n" + data);
            }
        }
        return evidence;
    }

    /**
     * 基于每个工具返回的 name 与文本抽取结构化观测，供回答一致性校验使用；
     * 不改变返回给模型的工具文本。
     */
    private List<ToolObservation> toolObservations(ToolExecutionResult result) {
        if (result == null || result.conversationHistory() == null) {
            return List.of();
        }
        List<ToolObservation> observations = new java.util.ArrayList<>();
        for (Message message : result.conversationHistory()) {
            if (!(message instanceof ToolResponseMessage responseMessage)) {
                continue;
            }
            for (ToolResponseMessage.ToolResponse response : responseMessage.getResponses()) {
                observations.add(ToolObservationExtractor.extract(response.name(), response.responseData()));
            }
        }
        return observations;
    }

    private TokenUsage usage(ChatResponse response) {
        if (response == null || response.getMetadata() == null
                || response.getMetadata().getUsage() == null) {
            return TokenUsage.EMPTY;
        }
        Usage usage = response.getMetadata().getUsage();
        int prompt = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        int completion = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        Integer total = usage.getTotalTokens();
        return new TokenUsage(prompt, completion, total == null ? prompt + completion : total);
    }
}
