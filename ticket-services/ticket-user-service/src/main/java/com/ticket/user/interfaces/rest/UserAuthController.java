package com.ticket.user.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.user.application.CaptchaResult;
import com.ticket.user.application.LoginResult;
import com.ticket.user.application.UserAuthApplicationService;
import com.ticket.user.domain.model.User;
import com.ticket.user.interfaces.assembler.UserAssembler;
import com.ticket.user.interfaces.dto.CaptchaResponse;
import com.ticket.user.interfaces.dto.LoginRequest;
import com.ticket.user.interfaces.dto.LoginResponse;
import com.ticket.user.interfaces.dto.RegisterRequest;
import com.ticket.user.interfaces.dto.UserResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口：验证码、注册、登录、登出。全部为无状态 HTTP 接口，登录态由 JWT + Redis 会话承载。
 */
@Tag(name = "用户认证")
@RestController
@RequestMapping("/user/auth")
public class UserAuthController {

    private final UserAuthApplicationService userAuthApplicationService;

    public UserAuthController(UserAuthApplicationService userAuthApplicationService) {
        this.userAuthApplicationService = userAuthApplicationService;
    }

    @Operation(summary = "获取图形验证码", description = "返回 captchaId 与 PNG Base64，验证码在 Redis 保存 60 秒")
    @GetMapping("/captcha")
    public Result<CaptchaResponse> captcha() {
        CaptchaResult captcha = userAuthApplicationService.issueCaptcha();
        return Result.ok(UserAssembler.toCaptchaResponse(captcha));
    }

    @Operation(summary = "注册", description = "手机号或邮箱至少填一个（两者都可以作为登录账号，均全局唯一）；校验密码强度")
    @PostMapping("/register")
    public Result<UserResponse> register(@Valid @RequestBody RegisterRequest request) {
        User user = userAuthApplicationService.register(UserAssembler.toRegisterCommand(request));
        return Result.ok(UserAssembler.toUserResponse(user));
    }

    @Operation(summary = "登录", description = "account 支持手机号或邮箱（兼容旧字段 mobile）；连续失败 5 次锁定 15 分钟；可带 channelCode 做渠道登录")
    @PostMapping("/login")
    public Result<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        LoginResult loginResult = userAuthApplicationService.login(UserAssembler.toLoginCommand(request));
        return Result.ok(UserAssembler.toLoginResponse(loginResult));
    }

    @Operation(summary = "登出", description = "删除 Redis 登录会话，JWT 由网关按会话是否有效决定是否放行")
    @PostMapping("/logout")
    public Result<Void> logout() {
        userAuthApplicationService.logout();
        return Result.ok();
    }
}
