package com.ticket.api.user.dto;

import java.time.LocalDateTime;

/**
 * 用户基础信息（跨服务传输用，永远不包含密码、完整手机号等敏感字段）。
 */
public record UserDTO(
        Long id,
        String mobile,
        String nickName,
        String avatar,
        String role,
        Integer status,
        LocalDateTime createTime
) {
}
