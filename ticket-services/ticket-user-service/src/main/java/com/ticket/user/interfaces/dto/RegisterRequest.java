package com.ticket.user.interfaces.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.Locale;

/**
 * 注册请求。
 * <p>
 * mobile 与 email 至少填一个（应用层校验）：手机号注册沿用图形验证码；邮箱注册当前不强制图形验证码。
 * mobile 不再 @NotBlank，因为邮箱注册的用户本来就没有手机号。
 * </p>
 */
public record RegisterRequest(

        /** 手机号；与 email 至少填一个（空串按未填写处理） */
        @Pattern(regexp = "^$|^1[3-9]\\d{9}$", message = "手机号格式不正确")
        String mobile,

        /** 邮箱；与 mobile 至少填一个，统一小写存储 */
        @Email(message = "邮箱格式不正确")
        @Size(max = 100, message = "邮箱最多 100 个字符")
        String email,

        @NotBlank(message = "密码不能为空")
        @Size(min = 8, max = 32, message = "密码长度需为 8-32 位")
        String password,

        @Size(max = 50, message = "昵称最多 50 个字符")
        String nickName,

        /** 图形验证码 ID：手机号注册必填（应用层校验），邮箱注册可不填 */
        String captchaId,

        /** 图形验证码：手机号注册必填（应用层校验），邮箱注册可不填 */
        String captchaCode
) {

    /**
     * 请求边界归一化：空白转 null、邮箱统一小写。归一化发生在 Bean Validation 之前，
     * 格式校验由上方注解完成，应用层只处理 null 或有效值，不再重复判空/清空白。
     */
    public RegisterRequest {
        mobile = mobile == null || mobile.isBlank() ? null : mobile.trim();
        email = email == null || email.isBlank() ? null : email.toLowerCase(Locale.ROOT).trim();
        nickName = nickName == null || nickName.isBlank() ? null : nickName.trim();
    }
}
