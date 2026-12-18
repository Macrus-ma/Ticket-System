package com.ticket.user.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.user.application.CaptchaResult;
import com.ticket.user.application.LoginResult;
import com.ticket.user.application.UserAuthService;
import com.ticket.common.security.jwt.JwtProperties;
import com.ticket.common.security.jwt.LoginSessions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;

import java.time.Duration;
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

    private final UserAuthService authService;
    private final JwtProperties jwtProperties;
    private final boolean secureCookie;

    public UserAuthController(UserAuthService authService, JwtProperties jwtProperties,
                              @Value("${ticket.security.session-cookie-secure:true}")
                              boolean secureCookie) {
        this.authService = authService;
        this.jwtProperties = jwtProperties;
        this.secureCookie = secureCookie;
    }

    @Operation(summary = "获取图形验证码", description = "返回 captchaId 与 PNG Base64，验证码在 Redis 保存 60 秒")
    @GetMapping("/captcha")
    public Result<CaptchaResponse> captcha() {
        CaptchaResult captcha = authService.issueCaptcha();
        return Result.ok(UserAssembler.toCaptchaResponse(captcha));
    }

    @Operation(summary = "注册", description = "手机号或邮箱至少填一个（两者都可以作为登录账号，均全局唯一）；校验密码强度")
    @PostMapping("/register")
    public Result<UserResponse> register(
            @Valid
            @RequestBody
            RegisterRequest request) {
        User user = authService.register(UserAssembler.toRegisterCommand(request));
        return Result.ok(UserAssembler.toUserResponse(user));
    }

    @Operation(summary = "登录", description = "account 支持手机号或邮箱（兼容旧字段 mobile）；连续失败 5 次锁定 15 分钟；可带 channelCode 做渠道登录")
    @PostMapping("/login")
    public Result<LoginResponse> login(
            @Valid
            @RequestBody
            LoginRequest request) {
        LoginResult loginResult = authService.login(UserAssembler.toLoginCommand(request));
        return Result.ok(UserAssembler.toLoginResponse(loginResult));
    }

    @Operation(summary = "浏览器登录", description = "登录凭证由 HttpOnly Cookie 承载")
    @PostMapping("/browser-login")
    public ResponseEntity<Result<UserResponse>> browserLogin(
            @Valid
            @RequestBody
            LoginRequest request) {
        LoginResult login = authService.login(UserAssembler.toLoginCommand(request));
        return ResponseEntity.ok().
                header(HttpHeaders.SET_COOKIE,
                        sessionCookie(login.token(), Duration.ofMinutes(jwtProperties.getExpireMinutes())).toString()).
                header(HttpHeaders.CACHE_CONTROL, "no-store").
                body(Result.ok(UserAssembler.toUserResponse(login.user())));
    }

    @Operation(summary = "登出", description = "撤销当前登录会话，同账号其他会话继续有效")
    @PostMapping("/logout")
    public ResponseEntity<Result<Void>> logout() {
        authService.logout();
        return ResponseEntity.ok().
                header(HttpHeaders.SET_COOKIE, sessionCookie("", Duration.ZERO).toString()).
                body(Result.ok());
    }

    private ResponseCookie sessionCookie(String token, Duration maxAge) {
        return ResponseCookie.from(LoginSessions.COOKIE, token).
                httpOnly(true).
                secure(secureCookie).
                sameSite("Lax").
                path("/api").
                maxAge(maxAge).
                build();
    }
}
