package com.ticket.agent.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.confirmation.ConfirmationItem;
import com.ticket.agent.confirmation.ConfirmationRecord;
import com.ticket.agent.confirmation.ConfirmationToolCall;
import com.ticket.agent.tool.TicketActionTools;
import com.ticket.agent.tool.TicketTools;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 构造写操作预览和展示摘要，用户确认后再次核对退改签内容与金额。 */
@Component
@RequiredArgsConstructor
class ChatConfirmationSupport {

    private final ObjectMapper objectMapper;
    private final ChatToolFactory chatToolFactory;

    ConfirmationItem buildConfirmationItem(String key, AssistantMessage.ToolCall call,
                                                   Long userId, String chatId) {
        if (!"createOrder".equals(call.name()) && !"changeTicket".equals(call.name())
                && !"refundTicket".equals(call.name())) {
            return new ConfirmationItem(key, call.id(), call.name(), call.arguments(), null, null, null,
                    List.of(), null, null, null);
        }
        try {
            JsonNode args = objectMapper.readTree(call.arguments() == null ? "{}" : call.arguments());
            if ("createOrder".equals(call.name())) {
                Long programId = longValue(args, "programId");
                Long categoryId = longValue(args, "categoryId");
                Integer quantity = intValue(args, "quantity");
                String ticketUserName = textValue(args, "ticketUserName");
                TicketTools.OrderPreview preview = chatToolFactory.ticketTools(userId, chatId).
                        previewCreateOrder(programId, categoryId, quantity, ticketUserName);
                if (!preview.ok()) {
                    return new ConfirmationItem(key, call.id(), call.name(), call.arguments(), null, null,
                            quantity == null ? 1 : quantity, List.of(), null, null, preview.error());
                }
                return new ConfirmationItem(key, call.id(), call.name(), call.arguments(), preview.programTitle(),
                        preview.categoryName(), preview.quantity(), preview.buyerNames(), preview.unitPrice(),
                        preview.totalAmount(), null);
            }
            String ticketCode = textValue(args, "ticketCode");
            TicketActionTools tools = chatToolFactory.ticketActionTools(userId, chatId);
            TicketActionTools.ActionPreview preview = "changeTicket".equals(call.name())
                    ? tools.previewChangeTicket(ticketCode, longValue(args, "toCategoryId"), longValue(args, "toShowTimeId"))
                    : tools.previewRefundTicket(ticketCode);
            if (!preview.ok()) {
                return new ConfirmationItem(key, call.id(), call.name(), call.arguments(), null, null,
                        1, List.of(), null, null, preview.error());
            }
            return new ConfirmationItem(key, call.id(), call.name(), call.arguments(), preview.programTitle(),
                    preview.categoryName(), preview.quantity(), preview.buyerNames(), preview.unitPrice(),
                    preview.totalAmount(), null);
        } catch (JsonProcessingException | RuntimeException e) {
            return new ConfirmationItem(key, call.id(), call.name(), call.arguments(), null, null, null,
                    List.of(), null, null, "操作参数格式错误");
        }
    }

    /**
     * 用户批准后、真正执行写工具前重新做一次只读预校验：改签/退票的价格、状态或目标票档
     * 若在确认单有效期内发生变化，则 fail-closed，要求用户重新发起确认，避免按过期摘要执行。
     */
    void revalidateApprovedWriteTools(ConfirmationRecord record) {
        if (record.items() == null || record.assistantToolCalls() == null) {
            return;
        }
        for (ConfirmationItem item : record.items()) {
            if (!"changeTicket".equals(item.toolName()) && !"refundTicket".equals(item.toolName())) {
                continue;
            }
            ConfirmationToolCall storedCall = record.assistantToolCalls().stream().
                    filter(candidate -> Objects.equals(candidate.id(), item.toolCallId())).findFirst().
                    orElseThrow(() -> new BusinessException(ResultCode.PARAM_INVALID, "确认单工具调用缺失，请重新发起操作"));
            AssistantMessage.ToolCall call = new AssistantMessage.ToolCall(storedCall.id(), storedCall.type(),
                    storedCall.name(), storedCall.arguments());
            ConfirmationItem fresh = buildConfirmationItem(item.toolCallKey(), call, record.userId(), record.chatId());
            boolean changed = !fresh.ok()
                    || !Objects.equals(item.programTitle(), fresh.programTitle())
                    || !Objects.equals(item.categoryName(), fresh.categoryName())
                    || !Objects.equals(item.quantity(), fresh.quantity())
                    || !sameAmount(item.unitPrice(), fresh.unitPrice())
                    || !sameAmount(item.totalAmount(), fresh.totalAmount());
            if (changed) {
                String reason = fresh.ok() ? "操作内容已变化，请重新发起确认" : fresh.error();
                throw new BusinessException(ResultCode.PARAM_INVALID, reason);
            }
        }
    }

    private boolean sameAmount(BigDecimal left, BigDecimal right) {
        if (left == null || right == null) {
            return left == right;
        }
        return left.compareTo(right) == 0;
    }

    String summarizeConfirmation(List<ConfirmationItem> items, long expiresAt) {
        long minutes = Math.max(1L, (expiresAt - System.currentTimeMillis()) / 60_000L);
        StringBuilder summary = new StringBuilder("请确认本次操作（约 ").append(minutes).append(" 分钟内有效）：\n");
        for (ConfirmationItem item : items) {
            if ("createOrder".equals(item.toolName())) {
                summary.append("● 下单：节目《").append(item.programTitle()).
                        append("》，票档「").append(item.categoryName()).
                        append("」，数量 ").append(item.quantity()).
                        append(" 张，购票人：").append(String.join("、", item.buyerNames())).
                        append("，预估金额 ").append(formatAmount(item.totalAmount())).append(" 元\n");
            } else if ("changeTicket".equals(item.toolName())) {
                summary.append("● 改签：节目《").append(item.programTitle()).
                        append("》，目标票档「").append(item.categoryName()).
                        append("」，价差 ").append(formatAmount(item.totalAmount())).append(" 元\n");
            } else if ("refundTicket".equals(item.toolName())) {
                summary.append("● 退票：节目《").append(item.programTitle()).
                        append("》，票档「").append(item.categoryName()).
                        append("」，票面 ").append(formatAmount(item.unitPrice())).
                        append(" 元，预计退款 ").append(formatAmount(item.totalAmount())).append(" 元\n");
            } else {
                summary.append("● 操作：").append(item.toolName()).append("\n");
            }
        }
        return summary.append("点击下方确认后才会真正执行；价格或库存以实际结果为准。").toString();
    }

    Map<String, Object> confirmationEventPayload(String confirmationId, long expiresAt,
                                                         List<ConfirmationItem> items) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("confirmationId", confirmationId);
        payload.put("expiresAt", expiresAt);
        List<Map<String, Object>> displayItems = new ArrayList<>();
        for (ConfirmationItem item : items) {
            Map<String, Object> display = new LinkedHashMap<>();
            display.put("toolName", item.toolName());
            display.put("programTitle", item.programTitle());
            display.put("categoryName", item.categoryName());
            display.put("quantity", item.quantity());
            display.put("buyerNames", item.buyerNames());
            display.put("unitPrice", item.unitPrice());
            display.put("totalAmount", item.totalAmount());
            display.put("error", item.error());
            displayItems.add(display);
        }
        payload.put("items", displayItems);
        return payload;
    }

    private Long longValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isIntegralNumber()) {
            return value.asLong();
        }
        if (value.isTextual() && StringUtils.hasText(value.asText())) {
            return Long.parseLong(value.asText().trim());
        }
        return null;
    }

    private Integer intValue(JsonNode node, String field) {
        Long value = longValue(node, field);
        return value == null ? null : Math.toIntExact(value);
    }

    private String textValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private String formatAmount(BigDecimal amount) {
        return Objects.requireNonNullElse(amount, BigDecimal.ZERO).stripTrailingZeros().toPlainString();
    }
}
