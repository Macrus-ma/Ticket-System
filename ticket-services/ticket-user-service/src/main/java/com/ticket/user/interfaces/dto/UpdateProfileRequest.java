package com.ticket.user.interfaces.dto;

import jakarta.validation.constraints.Size;

/**
 * 资料更新请求。字段为空表示不修改。
 */
public record UpdateProfileRequest(

        @Size(max = 50, message = "昵称最多 50 个字符")
        String nickName,

        @Size(max = 255, message = "头像地址最多 255 个字符")
        String avatar
) {
}
