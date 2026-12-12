package com.ticket.agent.interfaces.rest;

import com.ticket.agent.application.StructuredApplicationService;
import com.ticket.agent.interfaces.dto.IntentRequest;
import com.ticket.agent.interfaces.dto.IntentResponse;
import com.ticket.agent.interfaces.dto.RecommendRequest;
import com.ticket.agent.interfaces.dto.RecommendResponse;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.util.TraceUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 结构化输出接口：意图识别与推荐条件解析。模型不可用时降级为确定性规则。
 */
@Tag(name = "AI 助手-结构化输出", description = "意图识别与推荐条件解析；模型不可用时降级为确定性规则")
@RestController
@RequestMapping("/agent/structured")
public class AgentStructuredController {

    private final StructuredApplicationService structuredApplicationService;

    public AgentStructuredController(StructuredApplicationService structuredApplicationService) {
        this.structuredApplicationService = structuredApplicationService;
    }

    @Operation(summary = "意图识别", description = "把自然语言解析成结构化意图（查节目/下单/查订单/闲聊等），供前端做路由")
    @PostMapping("/intent")
    public Result<IntentResponse> intent(@Valid @RequestBody IntentRequest request) {
        return Result.ok(structuredApplicationService.recognizeIntent(request.text(), UserContext.requireUserId(),
                TraceUtils.currentTraceIdOrEmpty()));
    }

    @Operation(summary = "推荐条件解析", description = "从自然语言中抽取城市/类型/关键词等推荐条件")
    @PostMapping("/recommend")
    public Result<RecommendResponse> recommend(@Valid @RequestBody RecommendRequest request) {
        return Result.ok(structuredApplicationService.recommend(request.text(), UserContext.requireUserId(),
                TraceUtils.currentTraceIdOrEmpty()));
    }
}
