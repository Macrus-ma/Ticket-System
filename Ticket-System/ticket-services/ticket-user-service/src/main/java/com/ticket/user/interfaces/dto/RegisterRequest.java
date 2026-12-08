package com.ticket.user.interfaces.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 注册请求。
 */
public record RegisterRequest(

        @NotBlank(message = "手机号不能为空")
        @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
        String mobile,

        @NotBlank(message = "密码不能为空")
        @Size(min = 8, max = 32, message = "密码长度需为 8-32 位")
        String password,

        @Size(max = 50, message = "昵称最多 50 个字符")
        String nickName,

        @NotBlank(message = "验证码 ID 不能为空")
        String captchaId,

        @NotBlank(message = "验证码不能为空")
        @Size(min = 4, max = 8, message = "验证码长度不正确")
        String captchaCode
) {
}
