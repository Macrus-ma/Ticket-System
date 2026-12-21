package com.ticket.agent.controller;

import com.ticket.agent.dto.PreferenceRequest;
import com.ticket.agent.service.UserPreferenceService;
import com.ticket.agent.vo.PreferenceResponse;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 用户显式偏好接口：只允许当前登录用户查看、添加、删除自己的偏好。
 */
@Tag(name = "AI 助手-偏好", description = "用户显式偏好的查看/添加/删除，默认 7 天有效")
@RestController
@RequestMapping("/agent/preferences")
@RequiredArgsConstructor
public class AgentPreferenceController {

    private final UserPreferenceService userPreferenceService;

    @Operation(summary = "我的偏好列表", description = "只返回当前登录用户自己的偏好及各自到期时间")
    @GetMapping
    public Result<List<PreferenceResponse>> list() {
        return Result.ok(userPreferenceService.list(UserContext.requireUserId()));
    }

    @Operation(summary = "添加偏好", description = "校验非空、长度与数量上限；写入时刷新整键 TTL")
    @PostMapping
    public Result<PreferenceResponse> add(@Valid
                                          @RequestBody PreferenceRequest request) {
        return Result.ok(userPreferenceService.add(UserContext.requireUserId(), request.content()));
    }

    @Operation(summary = "删除偏好", description = "只能删除当前用户自己的偏好")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable("id") String id) {
        userPreferenceService.delete(UserContext.requireUserId(), id);
        return Result.ok();
    }
}
