package com.ticket.agent.ai;

import com.ticket.agent.pii.PiiMaskingContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PiiMaskingToolCallbackTest {

    @Test
    @DisplayName("工具回调观察者拿到脱敏前原文，但返回模型的结果仍已脱敏")
    void exposesRawToObserverButReturnsMaskedResult() {
        ToolCallback delegate = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        when(delegate.getToolDefinition()).thenReturn(definition);
        when(definition.name()).thenReturn("getOrderDetail");
        when(delegate.call("{}")).thenReturn("手机号：13800138000，订单号：ORD-1");
        AtomicReference<String> rawResult = new AtomicReference<>();
        AtomicReference<String> maskedResult = new AtomicReference<>();
        PiiMaskingToolCallback callback = new PiiMaskingToolCallback(delegate, new PiiMaskingContext(),
                (tool, raw, masked) -> {
                    assertThat(tool).isEqualTo("getOrderDetail");
                    rawResult.set(raw);
                    maskedResult.set(masked);
                });

        String result = callback.call("{}");

        assertThat(rawResult.get()).contains("13800138000");
        assertThat(maskedResult.get()).doesNotContain("13800138000");
        assertThat(result).doesNotContain("13800138000");
    }
}
