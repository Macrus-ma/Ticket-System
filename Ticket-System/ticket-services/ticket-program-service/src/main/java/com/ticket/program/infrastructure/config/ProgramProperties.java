package com.ticket.program.infrastructure.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 节目服务可调参数。默认值与 02-service-spec 第 3 节一致，部署时可通过环境变量覆盖。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ticket.program")
public class ProgramProperties {

    /** 详情 Redis TTL（分钟） */
    private int detailCacheMinutes = 30;

    /** 详情 TTL 随机抖动上限（秒），防止缓存集体过期击穿数据库 */
    private int detailCacheJitterSeconds = 300;

    /** 票档列表 Redis TTL（分钟） */
    private int categoriesCacheMinutes = 10;

    /** 详情 Caffeine 本地缓存 TTL（分钟） */
    private int localCacheMinutes = 1;

    /** 详情 Caffeine 本地缓存最大条数 */
    private long localCacheMaxSize = 1000L;
}
