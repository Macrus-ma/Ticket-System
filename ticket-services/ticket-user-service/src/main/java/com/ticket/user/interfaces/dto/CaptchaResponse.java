package com.ticket.user.interfaces.dto;

/**
 * 验证码响应。imageBase64 为 PNG 的 Base64 编码。
 */
public record CaptchaResponse(String captchaId, String imageBase64) {
}
