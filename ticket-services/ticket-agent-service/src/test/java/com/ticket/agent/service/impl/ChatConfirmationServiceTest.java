package com.ticket.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.confirmation.ConfirmationItem;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChatConfirmationServiceTest {

    private final ChatConfirmationService confirmations = new ChatConfirmationService(new ObjectMapper(), null);

    @Test
    void refusesMalformedArgumentsBeforeCreatingTools() {
        AssistantMessage.ToolCall call = new AssistantMessage.ToolCall("tool-1", "function", "refundTicket", "{");
        ConfirmationItem preview = confirmations.buildConfirmationItem("key", call, 1L, "chat");
        assertThat(preview.ok()).isFalse();
        assertThat(preview.error()).isEqualTo("操作参数格式错误");
    }

    @Test
    void displaysRefundAmountWithoutIncludingRawToolArguments() {
        ConfirmationItem item = new ConfirmationItem("key", "tool-1", "refundTicket", "private-arguments",
                "演唱会", "A", 1, List.of(), BigDecimal.TEN, new BigDecimal("8.50"), null);
        assertThat(confirmations.summarizeConfirmation(List.of(item), 0)).contains("预计退款 8.5 元");
        var payload = confirmations.confirmationEventPayload("confirm-1", 123L, List.of(item));
        assertThat(payload).containsOnlyKeys("confirmationId", "expiresAt", "items");
        assertThat(payload.toString()).contains("8.50").doesNotContain("private-arguments");
    }
}
