package com.ticket.basedata.domain.model;

/**
 * 写入 Redis 的渠道验签缓存条目，是 base-data 与网关之间唯一的渠道契约。
 * <p>
 * 结构固定为 {@code {"code","name","signPublicKey","status"}}，刻意<b>不包含</b> tokenSecret：
 * 网关只需要公钥做签名校验，密钥不进缓存可以缩小泄露面；网关也不需要 token_secret 做任何事。
 * 字段名与网关 ChannelSignatureGlobalFilter 的解析代码一一对应，修改时必须同步网关。
 * </p>
 */
public record ChannelCacheEntry(
        String code,
        String name,
        String signPublicKey,
        Integer status
) {

    /** 从领域模型裁剪出可进缓存的最小字段集合（隐藏 tokenSecret） */
    public static ChannelCacheEntry from(Channel channel) {
        return new ChannelCacheEntry(channel.code(), channel.name(), channel.signPublicKey(), channel.status());
    }
}
