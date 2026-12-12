package com.ticket.common.redis.limit;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 固定窗口限流器。相比参考实现“Redis 规则 + Lua + Sentinel”三层叠加，
 * 这里保留最实用的一层：按 key 维度计数，超限直接拒绝，网关与业务服务都能复用。
 */
@Component
public class FixedWindowRateLimiter {

    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>("""
            local current = redis.call('INCR', KEYS[1])
            if current == 1 then
                redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            if current > tonumber(ARGV[2]) then
                return 0
            end
            return 1
            """, Long.class);

    private final StringRedisTemplate stringRedisTemplate;

    public FixedWindowRateLimiter(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    /**
     * @param key    限流维度，例如 user:{id}:order:create
     * @param limit  窗口内最大请求数
     * @param window 窗口大小
     * @return true 表示放行
     */
    public boolean tryAcquire(String key, int limit, Duration window) {
        Long result = stringRedisTemplate.execute(SCRIPT, List.of(key), String.valueOf(window.toMillis()), String.valueOf(limit));
        return result != null && result == 1L;
    }
}
