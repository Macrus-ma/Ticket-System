package com.ticket.common.redis.lock;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 进程内本地锁注册表，与 {@link RedisLock} 组成两级锁。
 * <p>
 * 为什么需要本地锁：
 * <ul>
 *     <li>同一 JVM 内并发抢同一个业务 key 时，先在本地排队，只有拿到本地锁的线程才去抢 Redis，
 *         避免把本机线程竞争放大成 Redis 的无效请求；</li>
 *     <li>Redis 抖动时，本地锁仍能保证单机临界区串行，属于最后一道兜底；</li>
 *     <li>本地锁与分布式锁的粒度必须一致（同一 key），否则两级锁没有意义。</li>
 * </ul>
 * 锁对象空闲 5 分钟回收，防止 key 无限增长。
 */
@Component
public class LocalLockRegistry {

    private static final long MAX_LOCKS = 10_000L;

    private final Cache<String, ReentrantLock> locks;

    public LocalLockRegistry() {
        this.locks = Caffeine.newBuilder()
                .maximumSize(MAX_LOCKS)
                .expireAfterAccess(Duration.ofMinutes(5))
                .build();
    }

    public ReentrantLock of(String key) {
        return locks.get(key, ignored -> new ReentrantLock());
    }
}
