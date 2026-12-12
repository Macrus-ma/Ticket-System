package com.ticket.user.interfaces.dto;

/**
 * 登录响应：token 用于后续请求的 Authorization 头，user 为精简用户信息。
 */
public record LoginResponse(String token, UserSummary user) {
}
