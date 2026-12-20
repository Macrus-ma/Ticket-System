package com.ticket.agent.infrastructure.tool;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 离线安全断言：写工具必须声明 requiresConfirmation，只读工具不能误声明确认。
 */
class AgentToolMetadataTest {

    @Test
    @DisplayName("改签/退票写工具要求确认，只读工具不需要确认")
    void writeToolsRequireConfirmationAndReadToolsDoNot() {
        ToolCallback[] writeCallbacks = ToolCallbacks.from(
                new TicketActionTools(null, 9001L, "chat-1", null));
        Map<String, ToolCallback> writes = Arrays.stream(writeCallbacks).
                collect(Collectors.toMap(callback -> callback.getToolDefinition().name(), callback -> callback));
        assertThat(writes).containsKeys("changeTicket", "refundTicket");
        assertThat(writes.values()).allMatch(callback -> callback.getToolMetadata().requiresConfirmation());

        ToolCallback[] readCallbacks = ToolCallbacks.from(
                new TicketReadTools(null, null, 9001L, "chat-1", null));
        assertThat(readCallbacks).isNotEmpty();
        assertThat(readCallbacks).allMatch(callback -> !callback.getToolMetadata().requiresConfirmation());
        assertThat(Arrays.stream(readCallbacks).map(callback -> callback.getToolDefinition().name()))
                .containsExactlyInAnyOrder("getMyTickets", "getTicketDetail", "getOrderDetail",
                        "getChangeOptions", "getRefundQuote");
    }
}
