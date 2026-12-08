package com.ticket.agent.interfaces.rest;

import com.ticket.agent.application.ObservabilityApplicationService;
import com.ticket.agent.interfaces.dto.ConversationStatResponse;
import com.ticket.agent.interfaces.dto.TodayStatsResponse;
import com.ticket.agent.interfaces.dto.TraceResponse;
import com.ticket.common.core.api.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * AI 可观测接口：供运营页面展示调用量、成功率、耗时、tokens 与最近链路。
 */
@RestController
@RequestMapping("/agent/observability")
public class AgentObservabilityController {

    private final ObservabilityApplicationService observabilityApplicationService;

    public AgentObservabilityController(ObservabilityApplicationService observabilityApplicationService) {
        this.observabilityApplicationService = observabilityApplicationService;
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
}
