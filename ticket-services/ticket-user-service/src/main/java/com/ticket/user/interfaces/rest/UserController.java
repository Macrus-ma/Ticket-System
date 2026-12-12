package com.ticket.user.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.user.application.UserProfileApplicationService;
import com.ticket.user.domain.model.User;
import com.ticket.user.interfaces.assembler.UserAssembler;
import com.ticket.user.interfaces.dto.UpdateProfileRequest;
import com.ticket.user.interfaces.dto.UserResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 当前登录用户资料接口。用户 ID 只从网关注入的 Header 获取，绝不从请求参数读取。
 */
@Tag(name = "用户资料")
@RestController
@RequestMapping("/user")
public class UserController {

    private final UserProfileApplicationService userProfileApplicationService;

    public UserController(UserProfileApplicationService userProfileApplicationService) {
        this.userProfileApplicationService = userProfileApplicationService;
    }

    @Operation(summary = "当前用户信息")
    @GetMapping("/me")
    public Result<UserResponse> me() {
        User user = userProfileApplicationService.getCurrentUser();
        return Result.ok(UserAssembler.toUserResponse(user));
    }

    @Operation(summary = "更新当前用户资料", description = "只允许修改昵称与头像，字段为空表示不修改")
    @PutMapping("/me")
    public Result<UserResponse> updateMe(@Valid @RequestBody UpdateProfileRequest request) {
        User user = userProfileApplicationService.updateCurrentProfile(
                UserAssembler.toUpdateProfileCommand(request));
        return Result.ok(UserAssembler.toUserResponse(user));
    }
}
