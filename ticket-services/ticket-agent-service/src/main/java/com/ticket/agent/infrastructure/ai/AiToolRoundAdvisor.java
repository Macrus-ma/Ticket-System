package com.ticket.agent.infrastructure.ai;

import com.ticket.agent.application.AiRoundRecorder;
import com.ticket.agent.application.TokenUsage;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 工具轮次上限与模型轮次轨迹顾问。
 * <p>
 * 为什么放在 ToolCallingAdvisor 内层（order = DEFAULT_ORDER + 1）：它在工具循环的每一次模型调用外层执行，
 * 能看到“第几轮模型调用”。达到预算后，下一次模型调用的请求里剥离全部工具定义，
 * 模型只能基于已有工具结果直接作答，等价于“最后一轮强制禁用工具”，而不是依赖模型自觉停止。
 * 同时记录每轮模型调用的耗时/工具/token；工具执行本身的耗时由 {@link TracingToolCallingManager} 记录。
 * </p>
 */
public class AiToolRoundAdvisor implements CallAdvisor, StreamAdvisor {

    public static final int ADVISOR_ORDER = ToolCallingAdvisor.DEFAULT_ORDER + 1;

    private final AiRoundRecorder recorder;

    public AiToolRoundAdvisor(AiRoundRecorder recorder) {
        this.recorder = recorder;
    }

    @Override
    public String getName() {
        return "AI Tool Round Advisor";
    }

    @Override
    public int getOrder() {
        return ADVISOR_ORDER;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        AiCallContext context = AiCallContext.from(request);
        if (context == null) {
            return chain.nextCall(request);
        }
        int round = context.beginModelRound();
        long start = System.currentTimeMillis();
        ChatClientRequest effective = round > context.maxRounds() ? withoutTools(request) : request;
        try {
            ChatClientResponse response = chain.nextCall(effective);
            ChatResponse chatResponse = response == null ? null : response.chatResponse();
            recorder.recordModelRound(context, round, System.currentTimeMillis() - start,
                    tokens(chatResponse), toolNames(chatResponse), finishReason(chatResponse));
            return response;
        } catch (RuntimeException e) {
            recorder.recordModelRoundFailure(context, round, System.currentTimeMillis() - start, e);
            throw e;
        }
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        AiCallContext context = AiCallContext.from(request);
        if (context == null) {
            return chain.nextStream(request);
        }
        int round = context.beginModelRound();
        long start = System.currentTimeMillis();
        ChatClientRequest effective = round > context.maxRounds() ? withoutTools(request) : request;
        AtomicReference<TokenUsage> usage = new AtomicReference<>(TokenUsage.EMPTY);
        java.util.Set<String> tools = ConcurrentHashMap.newKeySet();
        AtomicReference<String> finishReason = new AtomicReference<>("-");
        return chain.nextStream(effective).
                doOnNext(response -> {
                    ChatResponse chatResponse = response == null ? null : response.chatResponse();
                    if (chatResponse == null) {
                        return;
                    }
                    if (hasUsage(chatResponse)) {
                        usage.set(tokenUsage(chatResponse));
                    }
                    tools.addAll(toolNames(chatResponse));
                    String finish = finishReason(chatResponse);
                    if (finish != null && !finish.isBlank()) {
                        finishReason.set(finish);
                    }
                }).
                doOnComplete(() -> recorder.recordModelRound(context, round, System.currentTimeMillis() - start,
                        usage.get().totalTokens(), List.copyOf(tools), finishReason.get())).
                doOnError(error -> recorder.recordModelRoundFailure(context, round,
                        System.currentTimeMillis() - start, error));
    }

    /**
     * 轮次预算耗尽：只剥离工具定义，保留 toolContext 与模型/厂商选项（温度、模型名等）。
     * 使用 mutate() 走具体 provider 的 Builder，避免丢失非通用选项。
     */
    private ChatClientRequest withoutTools(ChatClientRequest request) {
        if (request.prompt() == null || !(request.prompt().getOptions() instanceof ToolCallingChatOptions options)) {
            return request;
        }
        ToolCallingChatOptions.Builder<?> builder = options.mutate();
        builder.toolCallbacks(List.of());
        ChatOptions stripped = builder.build();
        Prompt prompt = new Prompt(request.prompt().getInstructions(), stripped);
        return request.mutate().prompt(prompt).build();
    }

    private List<String> toolNames(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return List.of();
        }
        AssistantMessage output = response.getResult().getOutput();
        return output.getToolCalls() == null ? List.of()
                : output.getToolCalls().stream().map(AssistantMessage.ToolCall::name).distinct().toList();
    }

    private String finishReason(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getMetadata() == null) {
            return "-";
        }
        String finishReason = response.getResult().getMetadata().getFinishReason();
        return finishReason == null || finishReason.isBlank() ? "-" : finishReason;
    }

    private boolean hasUsage(ChatResponse response) {
        return response != null && response.getMetadata() != null && response.getMetadata().getUsage() != null;
    }

    private TokenUsage tokenUsage(ChatResponse response) {
        Usage usage = response.getMetadata().getUsage();
        int prompt = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        int completion = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        Integer total = usage.getTotalTokens();
        return new TokenUsage(prompt, completion, total == null ? prompt + completion : total);
    }

    private int tokens(ChatResponse response) {
        return hasUsage(response) ? tokenUsage(response).totalTokens() : 0;
    }
}
