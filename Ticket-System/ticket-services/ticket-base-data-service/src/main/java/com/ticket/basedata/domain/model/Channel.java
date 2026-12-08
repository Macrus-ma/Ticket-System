package com.ticket.basedata.domain.model;

/**
 * 渠道领域模型。
 * <p>
 * 渠道 = 对接方（例如第三方分销入口），开放 API 请求需携带渠道编码并用渠道私钥签名，
 * 网关用 {@code signPublicKey} 验签。{@code tokenSecret} 属于渠道调用方凭证，
 * 只用于后续换取 token 等场景，绝不出现在任何对外响应或 Redis 验签缓存中。
 * </p>
 *
 * @param id            雪花 ID
 * @param code          渠道编码，全局唯一；网关按该字段从 Redis Hash 中取渠道配置
 * @param name          渠道名称
 * @param signPublicKey 验签公钥（PEM 格式的 RSA 公钥），未配置时为空/ null
 * @param tokenSecret   渠道 token 密钥（按库表注释为加密存储），对外不返回
 * @param status        1 启用、0 禁用
 */
public record Channel(
        Long id,
        String code,
        String name,
        String signPublicKey,
        String tokenSecret,
        Integer status
) {

    /** 只有启用渠道才会进入网关验签缓存；禁用渠道等同于“网关不认识” */
    public boolean isEnabled() {
        return status != null && status == 1;
    }
}
