package com.ticket.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.confirmation.ConfirmationItem;
import com.ticket.agent.confirmation.ConfirmationRecord;
import com.ticket.agent.confirmation.ConfirmationToolCall;
import com.ticket.agent.tool.TicketActionTools;
import com.ticket.agent.tool.TicketTools;
import com.ticket.common.core.exception.BusinessException;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class ChatConfirmationSupportTest {

    private final ChatConfirmationSupport confirmations = new ChatConfirmationSupport(new ObjectMapper(), null);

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

    private final ChatToolFactory factory = mock(ChatToolFactory.class);
    private final TicketTools orders = mock(TicketTools.class);
    private final TicketActionTools actions = mock(TicketActionTools.class);
    private final ChatConfirmationSupport support = new ChatConfirmationSupport(new ObjectMapper(), factory);

    private ConfirmationItem preview(String tool, String args) {
        when(factory.ticketTools(1L, "chat")).thenReturn(orders);
        when(factory.ticketActionTools(1L, "chat")).thenReturn(actions);
        var call = new AssistantMessage.ToolCall("id", "function", tool, args);
        return support.buildConfirmationItem("key", call, 1L, "chat");
    }

    @Test
    void previewsOrderWithNumberAndStringIdentifiers() {
        when(orders.previewCreateOrder(1L, 2L, 1, "甲")).thenReturn(
                new TicketTools.OrderPreview(null, "演出", "A", 1, List.of("甲"), BigDecimal.TEN, BigDecimal.TEN));
        var order = preview("createOrder", """
                {"programId":1,"categoryId":"2","quantity":1,"ticketUserName":"甲"}
                """);
        assertThat(order.ok()).isTrue();
        when(orders.previewCreateOrder(any(), any(), any(), any())).thenReturn(
                new TicketTools.OrderPreview("余票不足", null, null, null, List.of(), null, null));
        assertThat(preview("createOrder", null).quantity()).isEqualTo(1);
        var invalid = preview("createOrder", """
                {"programId":null,"categoryId":" ","quantity":2,"ticketUserName":null}
                """);
        assertThat(invalid.quantity()).isEqualTo(2);
        assertThat(invalid.error()).isEqualTo("余票不足");
        assertThat(support.summarizeConfirmation(List.of(order, preview("other", "{}")), 1L)).
                contains("下单", "甲", "10 元", "other");
    }

    @Test
    void verifiesLatestPriceBeforeApprovingChangeOrRefund() {
        var initial = new TicketActionTools.ActionPreview("演出", "A", 1, List.of(), BigDecimal.TEN,
                BigDecimal.ONE, null);
        when(actions.previewChangeTicket("T", 2L, 3L)).thenReturn(initial);
        String args = """
                {"ticketCode":"T","toCategoryId":2,"toShowTimeId":3}
                """;
        var change = preview("changeTicket", args);
        assertThat(support.summarizeConfirmation(List.of(change), 1L)).contains("改签", "价差 1 元");
        var record = mock(ConfirmationRecord.class);
        when(record.userId()).thenReturn(1L);
        when(record.chatId()).thenReturn("chat");
        when(record.items()).thenReturn(List.of(change));
        when(record.assistantToolCalls()).thenReturn(List.of());
        assertThrows(BusinessException.class, () -> support.revalidateApprovedWriteTools(record));
        when(record.assistantToolCalls()).thenReturn(List.of(new ConfirmationToolCall("id", "function", "changeTicket", args)));
        support.revalidateApprovedWriteTools(record);
        for (var updated : List.of(
                new TicketActionTools.ActionPreview("其他", "A", 1, List.of(), BigDecimal.TEN, BigDecimal.ONE, null),
                new TicketActionTools.ActionPreview("演出", "B", 1, List.of(), BigDecimal.TEN, BigDecimal.ONE, null),
                new TicketActionTools.ActionPreview("演出", "A", 2, List.of(), BigDecimal.TEN, BigDecimal.ONE, null),
                new TicketActionTools.ActionPreview("演出", "A", 1, List.of(), null, BigDecimal.ONE, null),
                new TicketActionTools.ActionPreview("演出", "A", 1, List.of(), BigDecimal.TEN, BigDecimal.ZERO, null),
                new TicketActionTools.ActionPreview(null, null, null, List.of(), null, null, "已失效"))) {
            when(actions.previewChangeTicket("T", 2L, 3L)).thenReturn(updated);
            assertThrows(BusinessException.class, () -> support.revalidateApprovedWriteTools(record));
        }
        when(actions.previewRefundTicket("T")).thenReturn(initial);
        var refund = preview("refundTicket", args);
        var other = preview("other", "{}");
        when(record.items()).thenReturn(List.of(other, refund));
        when(record.assistantToolCalls()).thenReturn(List.of(new ConfirmationToolCall("id", "function", "refundTicket", args)));
        support.revalidateApprovedWriteTools(record);
        assertThat(refund.totalAmount()).isEqualByComparingTo("1.00");
    }
}
