package com.ticket.user.application;

import com.ticket.user.domain.model.User;

/**
 * 登录结果。token 与用户信息一起返回，避免前端再查一次 /user/me。
 */
public record LoginResult(String token, User user) {
}
