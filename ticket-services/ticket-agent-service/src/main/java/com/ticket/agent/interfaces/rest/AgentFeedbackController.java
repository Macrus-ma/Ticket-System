package com.ticket.agent.interfaces.rest;

import com.ticket.agent.application.FeedbackService;
import com.ticket.agent.interfaces.dto.FeedbackCandidateResponse;
import com.ticket.agent.interfaces.dto.FeedbackRequest;
import com.ticket.agent.interfaces.dto.FeedbackResponse;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 回答反馈接口：提交有用/没用与导出候选样本。
 * userId 只从网关/鉴权上下文读取；候选导出对管理员返回全量，普通用户仅返回自己的反馈。
 */
@Tag(name = "AI 助手-反馈", description = "回答有用/没用反馈与反思/评测候选样本导出")
@RestController
@RequestMapping("/agent/feedback")
@RequiredArgsConstructor
public class AgentFeedbackController {

    private final FeedbackService feedbackService;

    @Operation(summary = "提交回答反馈",
            description = "rating 为 1（有用）或 -1（没用）；校验会话归属，并补齐最近链路、知识版本与工具轨迹快照")
    @PostMapping
    public Result<FeedbackResponse> submit(@Valid @RequestBody FeedbackRequest request) {
        return Result.ok(feedbackService.submit(UserContext.requireUserId(), request));
    }

    @Operation(summary = "我的反馈列表", description = "按时间倒序返回当前用户的反馈，limit 默认 20、最大 100")
    @GetMapping
    public Result<List<FeedbackResponse>> list(@RequestParam(value = "limit", required = false) Integer limit) {
        return Result.ok(feedbackService.list(UserContext.requireUserId(), limit));
    }

    @Operation(summary = "反馈候选样本",
            description = "返回含反馈、最近消息/问题、知识版本与工具轨迹的样本；管理员可导出全量，普通用户仅自己的反馈")
    @GetMapping("/candidates")
    public Result<List<FeedbackCandidateResponse>> candidates(
            @RequestParam(value = "limit", required = false) Integer limit) {
        return Result.ok(feedbackService.listCandidates(UserContext.requireUserId(), UserContext.isAdmin(), limit));
    }
}
