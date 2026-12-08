package com.ticket.order.infrastructure.cache;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.order.domain.repository.OrderDelayQueueRepository;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Set;

/**
 * 超时关单延迟队列。score 用到期毫秒时间戳，扫描时只取已到期的成员，
 * 避免每轮全量扫描订单表。
 */
@Repository
public class RedisOrderDelayQueueRepository implements OrderDelayQueueRepository {

    private static final String DELAY_QUEUE_KEY = CommonConstants.REDIS_KEY_PREFIX + "order:delay";

    private final StringRedisTemplate stringRedisTemplate;

    public RedisOrderDelayQueueRepository(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    @Override
    public void schedule(String orderNumber, long delaySeconds) {
        long expireAt = System.currentTimeMillis() + delaySeconds * 1000L;
        stringRedisTemplate.opsForZSet().add(DELAY_QUEUE_KEY, orderNumber, expireAt);
    }

    @Override
    public List<String> findExpired(long nowEpochMilli, int limit) {
        Set<String> members = stringRedisTemplate.opsForZSet()
                .rangeByScore(DELAY_QUEUE_KEY, 0, nowEpochMilli, 0, limit);
        return members == null ? List.of() : List.copyOf(members);
    }

    @Override
    public void remove(String orderNumber) {
        stringRedisTemplate.opsForZSet().remove(DELAY_QUEUE_KEY, orderNumber);
    }
}
