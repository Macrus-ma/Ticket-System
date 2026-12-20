package com.ticket.agent.interfaces.rest;

import com.ticket.agent.interfaces.dto.ConversationStatResponse;
import com.ticket.agent.interfaces.dto.RagStatusResponse;
import com.ticket.agent.interfaces.dto.TodayStatsResponse;
import com.ticket.agent.interfaces.dto.TraceResponse;
import com.ticket.agent.application.ObservabilityService;
import com.ticket.common.core.api.Result;
import lombok.RequiredArgsConstructor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * AI 可观测接口：供运营页面展示调用量、成功率、耗时、tokens 与最近链路。
 */
@Tag(name = "AI 助手-可观测", description = "调用量/成功率/耗时/tokens 统计、最近链路、MCP 连接状态")
@RestController
@RequestMapping("/agent/observability")
@RequiredArgsConstructor
public class AgentObservabilityController {

    private final ObservabilityService observabilityService;

    @Operation(summary = "今日调用统计", description = "今日调用数、成功率、平均耗时、tokens 消耗")
    @GetMapping("/today")
    public Result<TodayStatsResponse> today() {
        return Result.ok(observabilityService.today());
    }

    @Operation(summary = "最近调用链", description = "按时间倒序返回 d_ai_trace，limit 默认由服务端决定")
    @GetMapping("/traces")
    public Result<List<TraceResponse>> traces(@RequestParam(value = "limit", required = false) Integer limit) {
        return Result.ok(observabilityService.traces(limit));
    }

    @Operation(summary = "会话统计", description = "按会话聚合的消息数、tokens 与最近活跃时间")
    @GetMapping("/conversations")
    public Result<List<ConversationStatResponse>> conversations() {
        return Result.ok(observabilityService.conversations());
    }

    /**
     * MCP 工具连接状态：客户端数、已初始化客户端数、已加载工具数、最近一次失败原因。
     * 运维助手首次使用 MCP 工具前可以先看这个接口确认连通性。
     */
    @Operation(summary = "MCP 连接状态", description = "客户端数、已初始化数、已加载工具数、最近一次失败原因；MCP 不可用时助手自动降级本地 OpsTools")
    @GetMapping("/mcp")
    public Result<Map<String, Object>> mcpStatus() {
        return Result.ok(observabilityService.mcpStatus());
    }

    /**
     * RAG/reranker 运行状态：ES active 索引是否就绪、cjk 映射版本与实际 CE 是否激活。
     * 不把缺模型直接映射为 /actuator/health DOWN，保留启动与启发式回退能力。
     */
    @Operation(summary = "RAG 与 reranker 状态", description = "ES 配置/active 索引是否存在、cjk 映射版本、reranker 是否实际激活")
    @GetMapping("/rag")
    public Result<RagStatusResponse> ragStatus() {
        return Result.ok(observabilityService.ragStatus());
    }
}
