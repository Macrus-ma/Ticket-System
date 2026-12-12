package com.ticket.basedata.interfaces.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 渠道新增/编辑请求。
 */
public record ChannelSaveRequest(

        @NotBlank(message = "渠道编码不能为空")
        @Size(max = 20, message = "渠道编码最多 20 个字符")
        @Pattern(regexp = "[A-Za-z0-9_-]*", message = "渠道编码只能包含字母、数字、下划线和中划线")
        String code,

        @NotBlank(message = "渠道名称不能为空")
        @Size(max = 50, message = "渠道名称最多 50 个字符")
        String name,

        /** PEM 格式 RSA 公钥，可为空（尚未配置时网关对该渠道返回 403） */
        @Size(max = 8192, message = "验签公钥过长")
        String signPublicKey,

        /** 渠道 token 密钥（敏感字段，任何响应都不会回显） */
        @Size(max = 255, message = "渠道密钥最多 255 个字符")
        String tokenSecret,

        /** 1 启用、0 禁用；为空时按启用处理 */
        @Min(value = 0, message = "渠道状态只支持 1 启用 / 0 禁用")
        @Max(value = 1, message = "渠道状态只支持 1 启用 / 0 禁用")
        Integer status
) {

    /**
     * 请求边界归一化：编码/名称/公钥 trim，公钥空白转 null、密钥空白转空串。
     * 归一化发生在 Bean Validation 之前，应用层只处理归一化后的值，不再重复清理空白。
     */
    public ChannelSaveRequest {
        code = code == null ? null : code.trim();
        name = name == null ? null : name.trim();
        signPublicKey = signPublicKey == null || signPublicKey.isBlank() ? null : signPublicKey.trim();
        tokenSecret = tokenSecret == null ? "" : tokenSecret.trim();
    }
}
