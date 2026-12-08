package com.ticket.basedata.interfaces.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 渠道新增/编辑请求。
 * <p>
 * 业务规则（编码格式、状态取值、PEM 公钥格式）放在应用层统一校验，
 * 这里只做“必填/长度”这类与 HTTP 入参强相关的约束，避免两处规则漂移。
 * </p>
 */
public record ChannelSaveRequest(

        @NotBlank(message = "渠道编码不能为空")
        @Size(max = 20, message = "渠道编码最多 20 个字符")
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
        Integer status
) {
}
