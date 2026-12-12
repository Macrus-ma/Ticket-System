package com.ticket.basedata.infrastructure.cache;

import com.ticket.basedata.application.ChannelApplicationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时预热渠道验签缓存。
 * <p>
 * 为什么需要预热：网关每次开放 API 请求都要查 Redis Hash，如果 Redis 里没有渠道数据，
 * 所有渠道请求都会 403。base-data 重启或 Redis 被清空后，靠“等第一个管理端写操作”恢复太被动，
 * 因此启动阶段主动全量重建一次。
 * </p>
 * <p>
 * 预热失败（例如 Redis 暂时不可用）只记录告警、不阻塞服务启动：基础数据服务本身仍可提供地区等接口，
 * 等 Redis 恢复后可通过再次重启或管理端任意渠道写操作触发同步。
 * </p>
 */
@Component
public class ChannelCacheWarmupRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ChannelCacheWarmupRunner.class);

    private final ChannelApplicationService channelApplicationService;

    public ChannelCacheWarmupRunner(ChannelApplicationService channelApplicationService) {
        this.channelApplicationService = channelApplicationService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            channelApplicationService.refreshChannelCache();
        } catch (RuntimeException e) {
            log.warn("渠道验签缓存预热失败（检查 Redis 是否可用）；网关开放 API 验签在缓存恢复前会返回 503", e);
        }
    }
}
