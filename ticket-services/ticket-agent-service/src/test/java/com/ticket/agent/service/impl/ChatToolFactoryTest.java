package com.ticket.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.ai.ReadToolMemoizingCallback;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.enums.AssistantType;
import com.ticket.agent.mcp.McpToolCatalog;
import com.ticket.agent.ops.OpsTools;
import com.ticket.agent.pii.PiiMaskingContext;
import com.ticket.agent.tool.ToolAuditRecorder;
import com.ticket.api.order.client.OrderClient;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.ticket.client.TicketClient;
import com.ticket.api.user.client.UserClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ChatToolFactoryTest {

    @Test
    @DisplayName("只读工具包装结果复用，写工具不包装")
    void wrapsReadOnlyCallbacksOnly() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getToolCalling().setAgentWriteEnabled(true);
        ChatToolFactory factory = new ChatToolFactory(
                mock(ProgramClient.class), mock(OrderClient.class), mock(UserClient.class),
                mock(TicketClient.class), mock(OpsTools.class), mock(McpToolCatalog.class),
                mock(OrderIdempotencyService.class), mock(ToolAuditRecorder.class),
                properties, new ObjectMapper());

        ToolCallback[] callbacks = factory.callbacksFor(AssistantType.AGENT, 1L, "chat",
                new PiiMaskingContext(), true);

        assertThat(find(callbacks, "getOrderDetail")).isInstanceOf(ReadToolMemoizingCallback.class);
        assertThat(find(callbacks, "createOrder")).isNotInstanceOf(ReadToolMemoizingCallback.class);
        assertThat(find(callbacks, "refundTicket")).isNotInstanceOf(ReadToolMemoizingCallback.class);
    }

    private ToolCallback find(ToolCallback[] callbacks, String name) {
        return Arrays.stream(callbacks).
                filter(callback -> name.equals(callback.getToolDefinition().name())).
                findFirst().
                orElseThrow();
    }
}
