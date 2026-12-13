package com.ticket.common.redis.lock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 Redis SET NX PX 的分布式锁。
 * <p>
 * 设计要点（参考实现 {@code @ServiceLock} 的问题修复）：
 * <ul>
 *     <li>加锁必须带过期时间，避免进程崩溃后锁永远不释放；</li>
 *     <li>锁 value 使用随机 token，释放时用 Lua 比较后删除，避免误删别人的锁；</li>
 *     <li>获取锁失败时明确抛错或返回失败，绝不在超时后继续执行临界区。</li>
 * </ul>
 */
@Component
public class RedisLock implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(RedisLock.class);

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private static final DefaultRedisScript<Long> EXPIRE_IF_HELD = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('PEXPIRE', KEYS[1], ARGV[2])
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate stringRedisTemplate;
    private final ScheduledExecutorService scheduledRenewals = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "ticket-redis-lock-renewal");
        thread.setDaemon(true);
        return thread;
    });

    public RedisLock(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    /**
     * 尝试加锁一次，不等待。
     *
     * @return 加锁成功返回持有凭证，失败返回空
     */
    public Optional<String> tryLock(String key, Duration leaseTime) {
        String token = UUID.randomUUID().toString();
        Boolean success = stringRedisTemplate.opsForValue().setIfAbsent(key, token, leaseTime);
        return Boolean.TRUE.equals(success) ? Optional.of(token) : Optional.empty();
    }

    /**
     * 在 waitTimeout 内自旋等待加锁，超时返回空。
     */
    public Optional<String> tryLock(String key, Duration leaseTime, Duration waitTimeout) {
        long deadline = System.currentTimeMillis() + waitTimeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            Optional<String> token = tryLock(key, leaseTime);
            if (token.isPresent()) {
                return token;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    /**
     * 释放锁：只有持有者才能删除。token 必须来自 {@link #tryLock} 的返回值。
     */
    public void unlock(String key, String token) {
        stringRedisTemplate.execute(UNLOCK_SCRIPT, List.of(key), token);
    }

    /**
     * 同一集群中的定时任务只由一个实例处理。本轮结束后保留剩余的最短间隔，防止错开的定时器重复扫库。
     */
    public void runScheduled(String key, Duration lease, Duration minimumInterval, Runnable task) {
        Optional<String> token = tryLock(key, lease);
        if (token.isEmpty()) {
            return;
        }
        long started = System.nanoTime();
        long renewalMs = Math.max(1, lease.toMillis() / 3);
        var active = new AtomicBoolean(true);
        var renewal = scheduledRenewals.scheduleWithFixedDelay(() -> {
            synchronized (active) {
                if (active.get()) {
                    try {
                        expireIfHeld(key, token.get(), lease.toMillis());
                    } catch (RuntimeException e) {
                        log.warn("定时任务锁续期失败 key={}", key, e);
                    }
                }
            }
        }, renewalMs, renewalMs, TimeUnit.MILLISECONDS);
        try {
            task.run();
        } finally {
            synchronized (active) {
                active.set(false);
                renewal.cancel(false);
                long elapsed = Duration.ofNanos(System.nanoTime() - started).toMillis();
                expireIfHeld(key, token.get(), Math.max(0, minimumInterval.toMillis() - elapsed));
            }
        }
    }

    private void expireIfHeld(String key, String token, long ttlMillis) {
        stringRedisTemplate.execute(EXPIRE_IF_HELD, List.of(key), token, Long.toString(ttlMillis));
    }

    @Override
    public void destroy() {
        scheduledRenewals.shutdownNow();
    }

    /**
     * 加锁执行模板方法：拿不到锁直接抛 IllegalStateException，由调用方决定是否转成业务异常。
     */
    public <T> T executeWithLock(String key, Duration leaseTime, Duration waitTimeout, Supplier<T> action) {
        Optional<String> token = tryLock(key, leaseTime, waitTimeout);
        if (token.isEmpty()) {
            throw new IllegalStateException("获取分布式锁失败：" + key);
        }
        try {
            return action.get();
        } finally {
            unlock(key, token.get());
        }
    }
}
