package com.ticket.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.ai.PiiMaskingToolCallback;
import com.ticket.agent.ai.ToolContractCallback;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.enums.AssistantType;
import com.ticket.agent.mcp.McpToolCatalog;
import com.ticket.agent.ops.OpsTools;
import com.ticket.agent.pii.PiiMaskingContext;
import com.ticket.agent.tool.TicketActionTools;
import com.ticket.agent.tool.TicketReadTools;
import com.ticket.agent.tool.TicketTools;
import com.ticket.agent.tool.ToolAuditRecorder;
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

    private static final Set<String> AGENT_READ_TOOL_NAMES = Set.of(
            "searchPrograms", "getProgramDetail", "listTicketCategories", "getLatestOrder");

    ToolCallback[] callbacksFor(AssistantType type, Long userId, String chatId, PiiMaskingContext pii,
                                            boolean allowAgentWrites) {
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
        List<ToolCallback> callbacks = new ArrayList<>();
        boolean fidelityEnabled = agentAiProperties.getGuard().isEvidenceFidelityEnabled();
        for (ToolCallback callback : localCallbacks) {
            ToolCallback masked = new PiiMaskingToolCallback(callback, pii);
            callbacks.add(fidelityEnabled ? new ToolContractCallback(masked, objectMapper) : masked);
        }
        for (ToolCallback callback : externalCallbacks) {
            callbacks.add(new PiiMaskingToolCallback(callback, pii));
        }
        return callbacks.toArray(ToolCallback[]::new);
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
