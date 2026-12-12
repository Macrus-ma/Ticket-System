package com.ticket.user.interfaces.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 登录请求。
 * <p>
 * 支持三种等价写法（应用层统一处理）：
 * <ul>
 *     <li>新客户端：{@code {"account":"13800000000","password":"..."}}（手机号或邮箱）；</li>
 *     <li>旧客户端：{@code {"mobile":"13800000000","password":"..."}}，行为保持不变；</li>
 *     <li>渠道登录：额外带 {@code channelCode}，服务端校验渠道存在且启用。</li>
 * </ul>
 * account / mobile 的“二者至少填一个”以及邮箱格式在应用层校验：邮箱允许的字符集比手机号宽，
 * 放 DTO 上容易出现两套规则不一致。
 * </p>
 */
public record LoginRequest(

        /** 手机号或邮箱，与 mobile 二选一 */
        @Size(max = 100, message = "账号长度不能超过 100 个字符")
        String account,

        /** 兼容旧客户端的手机号字段；空白按未填写处理，账号是否可用由应用层统一判断 */
        @Pattern(regexp = "^$|^1[3-9]\\d{9}$", message = "手机号格式不正确")
        String mobile,

        @NotBlank(message = "密码不能为空")
        String password,

        /** 渠道编码，为空表示普通登录 */
        @Size(max = 20, message = "渠道编码最多 20 个字符")
        String channelCode
) {

    /**
     * 请求边界归一化：空白转 null。account 是手机号/邮箱联合类型，格式与大小写归一化
     * 仍在应用层 resolveAccount 中完成；mobile/channelCode 归一化后应用层直接使用。
     */
    public LoginRequest {
        account = account == null || account.isBlank() ? null : account.trim();
        mobile = mobile == null || mobile.isBlank() ? null : mobile.trim();
        channelCode = channelCode == null || channelCode.isBlank() ? null : channelCode.trim();
    }
}
