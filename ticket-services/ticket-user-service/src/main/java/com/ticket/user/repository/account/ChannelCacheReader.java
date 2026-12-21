package com.ticket.user.repository.account;

import com.ticket.user.entity.account.ChannelInfo;

import java.util.Optional;

/**
 * 渠道缓存读取端口（用户服务只读）。
 * <p>
 * 渠道数据由 base-data 管理并写入 Redis Hash {@code ticket:basedata:channel}，
 * 用户服务不直接依赖 Redis 细节，通过该端口判断“渠道是否存在且启用”。
 * </p>
 */
public interface ChannelCacheReader {

    /** 查询启用渠道；不存在、已禁用或缓存损坏都返回 empty，由调用方统一按“渠道不可用”处理 */
    Optional<ChannelInfo> findEnabled(String channelCode);
}
