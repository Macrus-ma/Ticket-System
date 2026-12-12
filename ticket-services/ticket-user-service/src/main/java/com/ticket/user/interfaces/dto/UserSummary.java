package com.ticket.user.interfaces.dto;

/**
 * 登录响应中的用户摘要。不包含密码、邮箱等敏感/无关字段。
 */
public record UserSummary(Long id, String mobile, String nickName, String avatar, String role) {
}
