package com.ticket.agent.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.enums.AssistantType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReadToolMemoizingCallbackTest {

    @Test
    @DisplayName("同一模型上下文重复只读调用复用结果，写操作清空后重新执行")
    void reusesReadResultWithinContextAndClearsAfterWrite() {
        ToolCallback delegate = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        when(delegate.getToolDefinition()).thenReturn(definition);
        when(definition.name()).thenReturn("getOrderDetail");
        AtomicInteger calls = new AtomicInteger();
        when(delegate.call(anyString(), any(ToolContext.class)))
                .thenAnswer(invocation -> "result-" + calls.incrementAndGet());
        ReadToolMemoizingCallback callback = new ReadToolMemoizingCallback(delegate, new ObjectMapper());
        AiCallContext context = new AiCallContext(1L, "chat", "trace", AssistantType.AGENT, "local", 5);
        ToolContext toolContext = new ToolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY, context));

        String first = callback.call("{\"orderNumber\":\"ORD-1\",\"ticketCode\":\"TKT-1\"}", toolContext);
        String second = callback.call("{\"ticketCode\":\"TKT-1\",\"orderNumber\":\"ORD-1\"}", toolContext);
        assertThat(first).isEqualTo("result-1");
        assertThat(second).isEqualTo("result-1");
        verify(delegate, times(1)).call(anyString(), any(ToolContext.class));

        context.clearReadToolResults();
        String afterClear = callback.call("{\"orderNumber\":\"ORD-1\",\"ticketCode\":\"TKT-1\"}", toolContext);
        assertThat(afterClear).isEqualTo("result-2");
        verify(delegate, times(2)).call(anyString(), any(ToolContext.class));
    }

    @Test
    @DisplayName("不同参数或不同上下文不共享只读工具结果")
    void separatesArgumentsAndContexts() {
        ToolCallback delegate = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        when(delegate.getToolDefinition()).thenReturn(definition);
        when(definition.name()).thenReturn("getOrderDetail");
        AtomicInteger calls = new AtomicInteger();
        when(delegate.call(anyString(), any(ToolContext.class)))
                .thenAnswer(invocation -> "result-" + calls.incrementAndGet());
        ReadToolMemoizingCallback callback = new ReadToolMemoizingCallback(delegate, new ObjectMapper());
        ToolContext firstContext = new ToolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY,
                new AiCallContext(1L, "chat-1", "trace", AssistantType.AGENT, "local", 5)));
        ToolContext secondContext = new ToolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY,
                new AiCallContext(1L, "chat-2", "trace", AssistantType.AGENT, "local", 5)));

        assertThat(callback.call("{\"orderNumber\":\"ORD-1\"}", firstContext)).isEqualTo("result-1");
        assertThat(callback.call("{\"orderNumber\":\"ORD-2\"}", firstContext)).isEqualTo("result-2");
        assertThat(callback.call("{\"orderNumber\":\"ORD-1\"}", secondContext)).isEqualTo("result-3");
        verify(delegate, times(3)).call(anyString(), any(ToolContext.class));
    }
}
