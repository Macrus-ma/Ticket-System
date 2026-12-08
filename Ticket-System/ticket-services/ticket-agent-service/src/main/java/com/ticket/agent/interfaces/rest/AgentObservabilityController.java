package com.ticket.agent.interfaces.rest;

import com.ticket.agent.application.ObservabilityApplicationService;
import com.ticket.agent.infrastructure.mcp.McpToolCatalog;
import com.ticket.agent.interfaces.dto.ConversationStatResponse;
import com.ticket.agent.interfaces.dto.TodayStatsResponse;
import com.ticket.agent.interfaces.dto.TraceResponse;
import com.ticket.common.core.api.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * AI 可观测接口：供运营页面展示调用量、成功率、耗时、tokens 与最近链路。
 */
@RestController
@RequestMapping("/agent/observability")
public class AgentObservabilityController {

    private final ObservabilityApplicationService observabilityApplicationService;

    private final McpToolCatalog mcpToolCatalog;

    public AgentObservabilityController(ObservabilityApplicationService observabilityApplicationService,
                                        McpToolCatalog mcpToolCatalog) {
        this.observabilityApplicationService = observabilityApplicationService;
        this.mcpToolCatalog = mcpToolCatalog;
    }

    @GetMapping("/today")
    public Result<TodayStatsResponse> today() {
        return Result.ok(observabilityApplicationService.today());
    }

    @GetMapping("/traces")
    public Result<List<TraceResponse>> traces(@RequestParam(value = "limit", required = false) Integer limit) {
        return Result.ok(observabilityApplicationService.traces(limit));
    }

    @GetMapping("/conversations")
    public Result<List<ConversationStatResponse>> conversations() {
        return Result.ok(observabilityApplicationService.conversations());
    }

    /**
     * MCP 工具连接状态：客户端数、已初始化客户端数、已加载工具数、最近一次失败原因。
     * 运维助手首次使用 MCP 工具前可以先看这个接口确认连通性。
     */
    @GetMapping("/mcp")
    public Result<Map<String, Object>> mcpStatus() {
        return Result.ok(mcpToolCatalog.status());
    }
}
