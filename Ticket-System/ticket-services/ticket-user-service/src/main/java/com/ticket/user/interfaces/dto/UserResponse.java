package com.ticket.user.interfaces.dto;

/**
 * 当前用户信息响应。
 */
public record UserResponse(
        Long id,
        String mobile,
        String nickName,
        String avatar,
        String role,
        Integer status
) {
}
