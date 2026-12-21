package com.ticket.user.entity.account;

/**
 * 渠道登录所需的渠道信息（从 base-data 写入 Redis Hash 的渠道 JSON 反序列化得到）。
 * <p>
 * 只保留登录校验需要的字段：是否存在、是否启用。signPublicKey 目前用户服务用不到，
 * 但保留该字段可以兼容完整 JSON；tokenSecret 从设计上就不在缓存里，所以这里也没有。
 * </p>
 */
public record ChannelInfo(
        String code,
        String name,
        String signPublicKey,
        Integer status
) {

    /** d_channel.status：1 启用、0 禁用 */
    public boolean isEnabled() {
        return status != null && status == 1;
    }
}
