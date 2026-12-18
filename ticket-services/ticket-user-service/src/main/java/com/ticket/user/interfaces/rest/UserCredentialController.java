package com.ticket.user.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.user.application.UserAuthService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/user")
public class UserCredentialController {

    private final UserAuthService authService;

    public UserCredentialController(UserAuthService authService) {
        this.authService = authService;
    }

    @Operation(summary = "修改当前账号密码并撤销所有会话")
    @PutMapping("/me/password")
    public Result<Void> changePassword(
            @Valid
            @RequestBody
            ChangePassword request) {
        authService.changePassword(request.oldPassword(), request.newPassword());
        return Result.ok();
    }

    @Operation(summary = "管理员禁用或恢复普通用户")
    @PutMapping("/admin/users/{userId}/status")
    public Result<Void> changeStatus(@PathVariable Long userId,
                                     @Valid
                                     @RequestBody
                                     ChangeStatus request) {
        authService.changeStatus(userId, request.enabled());
        return Result.ok();
    }

    public record ChangePassword(
            @NotBlank
            @Size(max = 72)
            String oldPassword,
            @NotBlank
            @Size(min = 8, max = 32)
            String newPassword) {
    }

    public record ChangeStatus(
            @NotNull
            Boolean enabled) {
    }
}
