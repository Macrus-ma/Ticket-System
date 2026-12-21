package com.ticket.user.vo.basedata;

/**
 * 渠道内部只读响应：只暴露验签必需的字段，不返回 tokenSecret。
 */
public record ChannelPublicResponse(
        String code,
        String name,
        String signPublicKey
) {
}
