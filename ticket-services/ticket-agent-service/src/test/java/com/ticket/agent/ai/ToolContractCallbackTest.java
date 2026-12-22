package com.ticket.agent.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ToolContractCallbackTest {

    @Test
    @DisplayName("本地工具返回统一 JSON 信封并保留原消息和关键字段")
    void wrapsLegacyToolResultWithJsonContract() throws Exception {
        ToolCallback delegate = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        when(delegate.getToolDefinition()).thenReturn(definition);
        when(definition.name()).thenReturn("getOrderDetail");
        when(delegate.call("{\"orderNumber\":\"ORD-9001-001\"}"))
                .thenReturn("订单详情：\n订单号：ORD-9001-001\n总金额：680.00 元");

        String result = new ToolContractCallback(delegate, new ObjectMapper())
                .call("{\"orderNumber\":\"ORD-9001-001\"}");

        JsonNode contract = new ObjectMapper().readTree(result);
        assertThat(contract.path("ok").asBoolean()).isTrue();
        assertThat(contract.path("tool").asText()).isEqualTo("getOrderDetail");
        assertThat(contract.path("status").asText()).isEqualTo("success");
        assertThat(contract.path("data").path("orderNumber").asText()).isEqualTo("ORD-9001-001");
        assertThat(contract.path("data").path("amount").asText()).isEqualTo("680.00");
        assertThat(contract.path("message").asText()).contains("订单号：ORD-9001-001");
        assertThat(contract.path("error").asText()).isEmpty();
        assertThat(contract.path("constraints").isArray()).isTrue();
    }

    @Test
    @DisplayName("工具失败时契约标记失败并保留原始失败消息")
    void marksFailureContract() throws Exception {
        ToolCallback delegate = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        when(delegate.getToolDefinition()).thenReturn(definition);
        when(definition.name()).thenReturn("createOrder");
        when(delegate.call("{}")).thenReturn("下单失败：库存不足。");

        String result = new ToolContractCallback(delegate, new ObjectMapper()).call("{}");

        JsonNode contract = new ObjectMapper().readTree(result);
        assertThat(contract.path("ok").asBoolean()).isFalse();
        assertThat(contract.path("status").asText()).isEqualTo("failure");
        assertThat(contract.path("error").asText()).isEqualTo("工具执行失败");
        assertThat(contract.path("message").asText()).contains("库存不足");
    }
}
