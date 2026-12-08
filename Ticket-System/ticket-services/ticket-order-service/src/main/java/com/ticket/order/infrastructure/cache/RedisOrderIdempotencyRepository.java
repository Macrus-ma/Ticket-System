package com.ticket.order.infrastructure.cache;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.order.domain.repository.OrderIdempotencyRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;

/**
 * 下单幂等键：SETNX 抢占，失败说明同一 clientToken 的请求正在进行。
 * 只作为第一道闸门，最终唯一性由 d_order.client_token 唯一索引保证。
 */
@Repository
public class RedisOrderIdempotencyRepository implements OrderIdempotencyRepository {

    private static final String KEY_PREFIX = CommonConstants.REDIS_KEY_PREFIX + "order:client:";

    private final StringRedisTemplate stringRedisTemplate;
    private final Duration ttl;

    public RedisOrderIdempotencyRepository(StringRedisTemplate stringRedisTemplate,
                                           @Value("${ticket.order.client-token-ttl-minutes:30}") long ttlMinutes) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.ttl = Duration.ofMinutes(ttlMinutes);
    }

    @Override
    public boolean tryAcquire(String clientToken) {
        Boolean acquired = stringRedisTemplate.opsForValue().setIfAbsent(KEY_PREFIX + clientToken, "1", ttl);
        return Boolean.TRUE.equals(acquired);
    }

    @Override
    public void release(String clientToken) {
        stringRedisTemplate.delete(KEY_PREFIX + clientToken);
    }
}
