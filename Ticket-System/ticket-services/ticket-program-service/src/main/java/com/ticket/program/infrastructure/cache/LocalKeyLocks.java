package com.ticket.program.infrastructure.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 进程内按 key 分段的可重入锁。
 * <p>
 * 用途：缓存击穿防护的「单飞」控制——同一个 key 只允许一个线程回源数据库，
 * 其余线程等锁后直接读缓存，避免缓存失效瞬间几十个线程同时打库。
 * 锁只在本 JVM 内生效，跨实例的并发回源仍可能发生，但已经能把单机压力压到 1 次查询。
 * </p>
 * <p>Caffeine 的 {@code get(key, mappingFunction)} 是线程安全的，天然完成“不存在则创建”的原子性；
 * 锁对象空闲 5 分钟后被回收，避免 key 无限增长。</p>
 */
@Component
public class LocalKeyLocks {

    private static final long MAX_LOCKS = 10_000L;

    private final Cache<String, ReentrantLock> locks;

    public LocalKeyLocks() {
        this.locks = Caffeine.newBuilder()
                .maximumSize(MAX_LOCKS)
                .expireAfterAccess(Duration.ofMinutes(5))
                .build();
    }

    public ReentrantLock of(String key) {
        return locks.get(key, ignored -> new ReentrantLock());
    }
}
