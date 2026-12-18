package com.ticket.api.user.dto;

/**
 * 服务间校验图形验证码。验证码一次性消费，校验通过后立即从 Redis 删除，防止重放。
 */
public record CaptchaVerifyCommand(
        String captchaId,
        String captchaCode
) {
}
