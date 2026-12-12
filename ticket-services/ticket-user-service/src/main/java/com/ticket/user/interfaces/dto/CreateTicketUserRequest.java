package com.ticket.user.interfaces.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 新增购票人请求。证件号只允许字母数字，长度 6-32，兼容身份证/护照/通行证。
 */
public record CreateTicketUserRequest(

        @NotBlank(message = "姓名不能为空")
        @Size(min = 2, max = 50, message = "姓名长度需为 2-50 个字符")
        String name,

        @NotNull(message = "证件类型不能为空")
        @Min(value = 1, message = "证件类型只支持 1 身份证、2 护照、3 港澳通行证")
        @Max(value = 3, message = "证件类型只支持 1 身份证、2 护照、3 港澳通行证")
        Integer idType,

        @NotBlank(message = "证件号不能为空")
        @Pattern(regexp = "^[0-9A-Za-z]{6,32}$", message = "证件号只能包含 6-32 位字母或数字")
        String idNumber,

        @Pattern(regexp = "^$|^1[3-9]\\d{9}$", message = "联系手机号格式不正确")
        String mobile
) {
}
