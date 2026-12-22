package com.ticket.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.ai.AiCallContext;
import com.ticket.agent.ai.PiiMaskingToolCallback;
import com.ticket.agent.ai.ReadToolMemoizingCallback;
import com.ticket.agent.ai.ToolContractCallback;
import com.ticket.agent.ai.ToolResultObserver;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.enums.AssistantType;
import com.ticket.agent.mcp.McpToolCatalog;
import com.ticket.agent.ops.OpsTools;
import com.ticket.agent.pii.PiiMaskingContext;
import com.ticket.agent.tool.TicketActionTools;
import com.ticket.agent.tool.TicketReadTools;
import com.ticket.agent.tool.TicketTools;
import com.ticket.agent.tool.ToolAuditRecorder;
import com.ticket.agent.tool.ToolHistoryTools;
import com.ticket.api.order.client.OrderClient;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.ticket.client.TicketClient;
import com.ticket.api.user.client.UserClient;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 按助手角色和当前请求创建工具，写操作须同时通过配置与意图检查。 */
@Component
@RequiredArgsConstructor
class ChatToolFactory {

    private final ProgramClient programClient;
    private final OrderClient orderClient;
    private final UserClient userClient;
    private final TicketClient ticketClient;
    private final OpsTools opsTools;
    private final McpToolCatalog mcpToolCatalog;
    private final OrderIdempotencyService orderIdempotencyService;
    private final ToolAuditRecorder toolAuditRecorder;
    private final AgentAiProperties agentAiProperties;
    private final ObjectMapper objectMapper;
    private final ToolHistoryService toolHistoryService;

    private static final Set<String> AGENT_READ_TOOL_NAMES = Set.of(
            "searchPrograms", "getProgramDetail", "listTicketCategories", "getLatestOrder");

    /** 只对明确只读的工具启用结果复用；未知 MCP 工具与写工具不缓存。 */
    private static final Set<String> READ_ONLY_TOOL_NAMES = Set.of(
            "searchPrograms", "getProgramDetail", "listTicketCategories", "getLatestOrder",
            "getMyTickets", "getTicketDetail", "getOrderDetail", "getChangeOptions", "getRefundQuote",
            "getServiceList", "getServiceHealth", "getJvmMetrics", "queryOperationLogs", "queryAiTraces");

    ToolCallback[] callbacksFor(AssistantType type, Long userId, String chatId, PiiMaskingContext pii,
                                            boolean allowAgentWrites) {
        return callbacksFor(type, userId, chatId, pii, allowAgentWrites, null);
    }

    ToolCallback[] callbacksFor(AssistantType type, Long userId, String chatId, PiiMaskingContext pii,
                                boolean allowAgentWrites, AiCallContext callContext) {
        List<ToolCallback> localCallbacks = new ArrayList<>();
        List<ToolCallback> externalCallbacks = new ArrayList<>();
        if (type == AssistantType.ASSISTANT) {
            // 工具实例按请求创建，把 userId/chatId 固化进去，避免异步线程丢失 UserContext
            localCallbacks.addAll(List.of(ToolCallbacks.from(ticketTools(userId, chatId))));
        } else if (type == AssistantType.AGENT) {
            // 统一入口默认只挂只读工具；写工具由独立开关控制，后续在确认机制下接入。
            List<ToolCallback> ticketCallbacks = List.of(ToolCallbacks.from(ticketTools(userId, chatId)));
            localCallbacks.addAll(filterToolCallbacks(ticketCallbacks, AGENT_READ_TOOL_NAMES));
            localCallbacks.addAll(List.of(ToolCallbacks.from(new TicketReadTools(
                    ticketClient, orderClient, userId, chatId, toolAuditRecorder))));
            if (agentAiProperties.getToolCalling().isAgentWriteEnabled() && allowAgentWrites) {
                localCallbacks.addAll(filterToolCallbacks(ticketCallbacks, Set.of("createOrder")));
                localCallbacks.addAll(List.of(ToolCallbacks.from(ticketActionTools(userId, chatId))));
            }
        } else if (type == AssistantType.OPS) {
            localCallbacks.addAll(List.of(ToolCallbacks.from(opsTools)));
            externalCallbacks.addAll(List.of(mcpToolCatalog.toolCallbacks()));
        }
        if (toolHistoryService.enabled() && type != AssistantType.RULE) {
            localCallbacks.addAll(List.of(ToolCallbacks.from(
                    new ToolHistoryTools(toolHistoryService, userId, chatId))));
        }
        List<ToolCallback> callbacks = new ArrayList<>();
        boolean fidelityEnabled = agentAiProperties.getGuard().isEvidenceFidelityEnabled();
        ToolResultObserver observer = callContext == null ? null
                : (tool, raw, masked) -> toolHistoryService.archive(callContext, tool, raw, masked);
        for (ToolCallback callback : localCallbacks) {
            ToolCallback masked = new PiiMaskingToolCallback(callback, pii, observer);
            ToolCallback visible = fidelityEnabled ? new ToolContractCallback(masked, objectMapper) : masked;
            callbacks.add(memoizeIfReadOnly(visible));
        }
        for (ToolCallback callback : externalCallbacks) {
            callbacks.add(memoizeIfReadOnly(new PiiMaskingToolCallback(callback, pii, observer)));
        }
        return callbacks.toArray(ToolCallback[]::new);
    }

    private ToolCallback memoizeIfReadOnly(ToolCallback callback) {
        return READ_ONLY_TOOL_NAMES.contains(callback.getToolDefinition().name())
                ? new ReadToolMemoizingCallback(callback, objectMapper)
                : callback;
    }

    TicketTools ticketTools(Long userId, String chatId) {
        return new TicketTools(programClient, orderClient, userClient, userId, chatId, toolAuditRecorder,
                orderIdempotencyService);
    }

    TicketActionTools ticketActionTools(Long userId, String chatId) {
        return new TicketActionTools(ticketClient, userId, chatId, toolAuditRecorder);
    }

    private List<ToolCallback> filterToolCallbacks(List<ToolCallback> callbacks, Set<String> allowedNames) {
        return callbacks.stream().
                filter(callback -> allowedNames.contains(callback.getToolDefinition().name())).
                toList();
    }
}
