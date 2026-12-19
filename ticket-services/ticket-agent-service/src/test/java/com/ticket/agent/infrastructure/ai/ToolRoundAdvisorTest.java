package com.ticket.agent.infrastructure.ai;

import com.ticket.agent.application.AiRoundRecorder;
import com.ticket.agent.domain.model.AssistantType;
import com.ticket.agent.domain.model.OperationLog;
import com.ticket.agent.domain.repository.OperationLogRepository;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import reactor.core.publisher.Flux;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证内层轮次顾问确实位于 ToolCallingAdvisor 内部：达到轮次预算后下一次模型请求不再携带工具，
 * 同时工具真实执行一次、每轮模型/工具轨迹落库。使用脚本化假 ChatModel，完全离线。
 */
class ToolRoundAdvisorTest {

    @Test
    @DisplayName("工具轮次达到上限后下一次模型调用被剥离工具，并记录模型与工具轮次")
    void stripsToolsAfterRoundBudgetAndRecordsRounds() {
        List<OperationLog> logs = new ArrayList<>();
        OperationLogRepository repository = new OperationLogRepository() {
            @Override
            public List<OperationLog> search(String keyword, String level, String traceId, int limit) {
                return List.of();
            }

            @Override
            public void save(OperationLog operationLog) {
                logs.add(operationLog);
            }
        };
        AiRoundRecorder recorder = new AiRoundRecorder(repository);
        ToolCallingManager manager = new TracingToolCallingManager(
                DefaultToolCallingManager.builder().
                        observationRegistry(ObservationRegistry.NOOP).
                        unlimitedCallsPerTool().
                        unlimitedTotalToolCalls().
                        toolCallConfirmationPolicy(ToolCallConfirmationPolicy.fromToolMetadata()).
                        build(), recorder);
        ScriptedChatModel model = new ScriptedChatModel();
        model.responses.add(toolCall("call-1", "echo", "{\"value\":\"hi\"}"));
        model.responses.add(text("done"));
        ChatClient client = ChatClient.builder(model, ObservationRegistry.NOOP, null, null,
                        ToolCallingAdvisor.builder().toolCallingManager(manager)).
                defaultAdvisors(new AiToolRoundAdvisor(recorder)).
                build();
        AiCallContext context = new AiCallContext(1L, "chat-1", "trace-1", AssistantType.ASSISTANT, "fake", 1);
        EchoTool tool = new EchoTool();

        ChatResponse response = client.prompt().
                user("hi").
                tools(tool).
                toolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY, context)).
                call().
                chatResponse();

        assertThat(model.toolCallbackCounts).containsExactly(1, 0);
        assertThat(tool.values).containsExactly("hi");
        assertThat(response.getResult().getOutput().getText()).isEqualTo("done");
        assertThat(context.toolRounds()).isEqualTo(1);
        assertThat(logs).extracting(OperationLog::message).
                anyMatch(message -> message.contains("AI模型轮次 round=1") && message.contains("工具=echo")).
                anyMatch(message -> message.contains("AI模型轮次 round=2")).
                anyMatch(message -> message.contains("AI工具轮次 round=1") && message.contains("工具=echo"));
    }

    @Test
    @DisplayName("requiresConfirmation 工具先暂停不执行，按决策批准后只执行一次")
    void pausesConfirmationToolAndResumesWithDecision() {
        AiRoundRecorder recorder = new AiRoundRecorder(new OperationLogRepository() {
            @Override
            public List<OperationLog> search(String keyword, String level, String traceId, int limit) {
                return List.of();
            }

            @Override
            public void save(OperationLog operationLog) {
            }
        });
        ToolCallingManager manager = new TracingToolCallingManager(
                DefaultToolCallingManager.builder().
                        observationRegistry(ObservationRegistry.NOOP).
                        unlimitedCallsPerTool().
                        unlimitedTotalToolCalls().
                        toolCallConfirmationPolicy(ToolCallConfirmationPolicy.fromToolMetadata()).
                        build(), recorder);
        ScriptedChatModel model = new ScriptedChatModel();
        model.responses.add(toolCall("call-1", "confirmEcho", "{\"value\":\"pay\"}"));
        ChatClient client = ChatClient.builder(model, ObservationRegistry.NOOP, null, null,
                        ToolCallingAdvisor.builder().toolCallingManager(manager)).
                defaultAdvisors(new AiToolRoundAdvisor(recorder)).
                build();
        AiCallContext context = new AiCallContext(1L, "chat-1", "trace-1", AssistantType.ASSISTANT, "fake", 3);
        ConfirmTool tool = new ConfirmTool();

        ChatResponse paused = client.prompt().
                user("hi").
                tools(tool).
                toolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY, context)).
                call().
                chatResponse();

        assertThat(ToolCallDecisions.isAwaitingDecision(paused)).isTrue();
        assertThat(tool.values).isEmpty();
        List<String> awaiting = ToolCallDecisions.awaitingDecision(paused);
        assertThat(awaiting).isNotEmpty();

        AssistantMessage assistant = paused.getResult().getOutput();
        List<Message> messages = new ArrayList<>();
        messages.add(new UserMessage("hi"));
        messages.add(assistant);
        ChatOptions options = DefaultToolCallingChatOptions.builder().
                toolCallbacks(ToolCallbacks.from(tool)).
                toolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY, context)).
                build();
        ToolExecutionResult result = manager.executeToolCalls(new Prompt(messages, options), paused,
                ToolCallDecisions.of(awaiting.stream().map(ToolCallDecision::allow).toArray(ToolCallDecision[]::new)));

        assertThat(tool.values).containsExactly("pay");
        assertThat(result.conversationHistory()).last().isInstanceOf(
                org.springframework.ai.chat.messages.ToolResponseMessage.class);
    }

    @Test
    @DisplayName("流式调用遇到确认工具时返回暂停响应且不执行工具")
    void pausesConfirmationToolInStream() {
        AiRoundRecorder recorder = new AiRoundRecorder(new OperationLogRepository() {
            @Override
            public List<OperationLog> search(String keyword, String level, String traceId, int limit) {
                return List.of();
            }

            @Override
            public void save(OperationLog operationLog) {
            }
        });
        ToolCallingManager manager = new TracingToolCallingManager(
                DefaultToolCallingManager.builder().
                        observationRegistry(ObservationRegistry.NOOP).
                        unlimitedCallsPerTool().
                        unlimitedTotalToolCalls().
                        toolCallConfirmationPolicy(ToolCallConfirmationPolicy.fromToolMetadata()).
                        build(), recorder);
        ScriptedChatModel model = new ScriptedChatModel();
        model.responses.add(toolCall("call-1", "confirmEcho", "{\"value\":\"stream\"}"));
        ChatClient client = ChatClient.builder(model, ObservationRegistry.NOOP, null, null,
                        ToolCallingAdvisor.builder().toolCallingManager(manager)).
                defaultAdvisors(new AiToolRoundAdvisor(recorder)).
                build();
        AiCallContext context = new AiCallContext(1L, "chat-1", "trace-1", AssistantType.ASSISTANT, "fake", 3);
        ConfirmTool tool = new ConfirmTool();

        List<ChatResponse> chunks = client.prompt().
                user("hi").
                tools(tool).
                toolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY, context)).
                stream().
                chatResponse().
                collectList().
                block();

        assertThat(chunks).isNotEmpty();
        assertThat(ToolCallDecisions.isAwaitingDecision(chunks.getLast())).isTrue();
        assertThat(tool.values).isEmpty();
    }

    static class EchoTool {

        private final List<String> values = new ArrayList<>();

        @Tool(name = "echo", description = "echo")
        public String echo(@ToolParam(description = "value") String value) {
            values.add(value);
            return "echo:" + value;
        }
    }

    static class ConfirmTool {

        private final List<String> values = new ArrayList<>();

        @Tool(name = "confirmEcho", description = "echo needing confirmation", requiresConfirmation = true)
        public String confirmEcho(@ToolParam(description = "value") String value) {
            values.add(value);
            return "echo:" + value;
        }
    }

    static final class ScriptedChatModel implements ChatModel {

        private final Deque<ChatResponse> responses = new ArrayDeque<>();

        private final List<Integer> toolCallbackCounts = new ArrayList<>();

        @Override
        public ChatResponse call(Prompt prompt) {
            int count = prompt.getOptions() instanceof ToolCallingChatOptions options
                    ? options.getToolCallbacks().size() : -1;
            toolCallbackCounts.add(count);
            return responses.removeFirst();
        }

        @Override
        public ChatOptions getOptions() {
            return DefaultToolCallingChatOptions.builder().build();
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            return Flux.just(call(prompt));
        }
    }

    private static ChatResponse toolCall(String id, String name, String arguments) {
        AssistantMessage message = AssistantMessage.builder().
                content("").
                toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", name, arguments))).
                build();
        return ChatResponse.builder().
                generations(List.of(new Generation(message,
                        ChatGenerationMetadata.builder().finishReason("tool_calls").build()))).
                build();
    }

    private static ChatResponse text(String text) {
        AssistantMessage message = AssistantMessage.builder().content(text).build();
        return ChatResponse.builder().
                generations(List.of(new Generation(message,
                        ChatGenerationMetadata.builder().finishReason("stop").build()))).
                build();
    }
}
