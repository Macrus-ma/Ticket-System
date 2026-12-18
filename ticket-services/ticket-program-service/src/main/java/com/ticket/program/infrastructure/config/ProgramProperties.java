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

    /** 票档列表 Caffeine 本地缓存 TTL（分钟） */
    private int categoriesLocalCacheMinutes = 1;

    /** 节目列表短缓存 TTL（秒）：热门分页短时间内复用，允许秒级延迟 */
    private int listCacheSeconds = 2;

    /** 节目列表短缓存最大条数，避免分页组合撑爆内存 */
    private long listCacheMaxSize = 500L;

    /** 空值缓存 TTL（秒）：布隆放行但库里不存在的 ID，用短 TTL 空值挡住重复回源 */
    private int nullCacheSeconds = 60;

    /** 跨实例缓存失效广播频道 */
    private String cacheEvictChannel = "ticket:cache:evict";

    /** 布隆过滤器配置（防缓存穿透） */
    private BloomSpec bloom = new BloomSpec();

    @Getter
    @Setter
    public static class BloomSpec {

        /** 是否启用；关闭后读路径退化为直查缓存 + 数据库 */
        private boolean enabled = true;

        /** 预计节目总数，决定位数组大小 */
        private long expectedInsertions = 100_000L;

        /** 可接受的误判率 */
        private double falsePositiveRate = 0.01d;

        /** Redis bitmap key */
        private String key = "ticket:bloom:program";
    }
}
