package com.ticket.user.dto.account;

/**
 * 验证码结果。imageBase64 是 PNG 图片的 Base64，不包含 data: 前缀。
 */
public record CaptchaResult(String captchaId, String imageBase64) {
}
