package com.ticket.basedata.interfaces.dto;

/**
 * 渠道响应（管理端）。故意不包含 tokenSecret：密钥只进不出，管理端需要时只能重置。
 */
public record ChannelResponse(
        Long id,
        String code,
        String name,
        String signPublicKey,
        Integer status
) {
}
