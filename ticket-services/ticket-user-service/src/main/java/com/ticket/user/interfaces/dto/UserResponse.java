package com.ticket.user.interfaces.dto;

/**
 * 当前用户信息响应。
 * <p>
 * email 可能为 null（手机号注册且未绑定邮箱）。返回的是用户自己的资料，不做脱敏；
 * 若未来对外展示他人资料，需要在装配层另做脱敏。
 * </p>
 */
public record UserResponse(
        Long id,
        String mobile,
        String nickName,
        String avatar,
        String email,
        String role,
        Integer status
) {
}
