package com.ticket.agent.infrastructure.cache;

import com.ticket.agent.application.cache.AgentKvStore;
import com.ticket.agent.application.cache.AgentKvStoreException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * Redis 键值存储实现。所有访问异常统一包装为 {@link AgentKvStoreException}，
 * 由调用方决定是退化为确定性哈希还是拒绝执行写操作。
 */
@Component
public class RedisAgentKvStore implements AgentKvStore {

    private final StringRedisTemplate redis;

    public RedisAgentKvStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Optional<String> get(String key) {
        try {
            return Optional.ofNullable(redis.opsForValue().get(key));
        } catch (RuntimeException e) {
            throw new AgentKvStoreException("读取 Agent 缓存失败", e);
        }
    }

    @Override
    public void set(String key, String value, Duration ttl) {
        try {
            redis.opsForValue().set(key, value, ttl);
        } catch (RuntimeException e) {
            throw new AgentKvStoreException("写入 Agent 缓存失败", e);
        }
    }

    @Override
    public boolean setIfAbsent(String key, String value, Duration ttl) {
        try {
            return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, value, ttl));
        } catch (RuntimeException e) {
            throw new AgentKvStoreException("写入 Agent 缓存失败", e);
        }
    }

    @Override
    public Optional<String> take(String key) {
        try {
            return Optional.ofNullable(redis.opsForValue().getAndDelete(key));
        } catch (RuntimeException e) {
            throw new AgentKvStoreException("消费 Agent 缓存失败", e);
        }
    }

    @Override
    public void delete(String key) {
        try {
            redis.delete(key);
        } catch (RuntimeException e) {
            throw new AgentKvStoreException("删除 Agent 缓存失败", e);
        }
    }

    @Override
    public long increment(String key, long delta, Duration ttl) {
        try {
            Long value = redis.opsForValue().increment(key, delta);
            if (value == null) {
                throw new AgentKvStoreException("Agent 缓存计数失败", null);
            }
            if (value == delta) {
                redis.expire(key, ttl);
            }
            return value;
        } catch (RuntimeException e) {
            throw new AgentKvStoreException("Agent 缓存计数失败", e);
        }
    }
}
