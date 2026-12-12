package com.ticket.gateway.filter;

import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.UUID;

/**
 * 滑动窗口限流器（Redis ZSET + Lua）。
 * <p>
 * 为什么不用固定窗口：固定窗口在窗口边界可以打出 2 倍流量（窗口末尾 + 下个窗口开头），
 * 滑动窗口用「时间戳 ZSET」保留最近一个窗口内的请求，先移除过期成员再计数，边界是平滑的。
 * </p>
 * <p>
 * 脚本一次完成「清理过期 → 判断是否超限 → 记录本次请求 → 续期」，避免多次往返和竞态；
 * 超限时返回需要等待的秒数，网关据此写 Retry-After 响应头。
 * </p>
 */
@Component
public class GatewayRateLimiter {

    private static final RedisScript<List> SLIDING_WINDOW_SCRIPT = new DefaultRedisScript<>("""
            local now = tonumber(ARGV[1])
            local window = tonumber(ARGV[2])
            local limit = tonumber(ARGV[3])
            local member = ARGV[4]
            redis.call('ZREMRANGEBYSCORE', KEYS[1], 0, now - window)
            local count = redis.call('ZCARD', KEYS[1])
            if count >= limit then
                local oldest = redis.call('ZRANGE', KEYS[1], 0, 0, 'WITHSCORES')
                local retryAfter = math.ceil(window / 1000)
                if oldest[2] then
                    retryAfter = math.max(1, math.ceil((tonumber(oldest[2]) + window - now) / 1000))
                end
                return {0, count, retryAfter}
            end
            redis.call('ZADD', KEYS[1], now, member)
            redis.call('PEXPIRE', KEYS[1], window)
            return {1, count + 1, 0}
            """, List.class);

    private final ReactiveStringRedisTemplate redisTemplate;

    public GatewayRateLimiter(ReactiveStringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 尝试获取一个配额。
     *
     * @param key           限流 key（规则名 + 维度值）
     * @param limit         窗口内允许的请求数
     * @param windowSeconds 窗口长度（秒）
     */
    public Mono<Decision> acquire(String key, int limit, long windowSeconds) {
        long now = System.currentTimeMillis();
        long windowMillis = Math.max(1L, windowSeconds) * 1000L;
        // member 用「时间戳 + 随机串」保证同一毫秒内的并发请求不会互相覆盖
        String member = now + ":" + UUID.randomUUID();
        List<String> args = List.of(
                String.valueOf(now),
                String.valueOf(windowMillis),
                String.valueOf(Math.max(1, limit)),
                member);
        return redisTemplate.execute(SLIDING_WINDOW_SCRIPT, List.of(key), args)
                .next()
                .map(values -> new Decision(
                        toLong(values, 0) == 1L,
                        toLong(values, 1),
                        toLong(values, 2)));
    }

    private long toLong(List<?> values, int index) {
        if (values == null || values.size() <= index) {
            return 0L;
        }
        Object value = values.get(index);
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** 限流决策：是否放行、剩余配额、建议等待秒数 */
    public record Decision(boolean allowed, long remaining, long retryAfterSeconds) {
    }
}
