package com.ticket.agent.application.cache;

import java.time.Duration;
import java.util.Optional;

/**
 * Agent 使用的带过期时间键值存储抽象。
 * Redis 是生产实现，单测用内存实现替换，避免测试依赖真实 Redis。
 */
public interface AgentKvStore {

    Optional<String> get(String key);

    void set(String key, String value, Duration ttl);

    boolean setIfAbsent(String key, String value, Duration ttl);

    /** 原子读取并删除，用于一次性消费确认单。 */
    Optional<String> take(String key);

    void delete(String key);

    /**
     * 原子自增计数器；键不存在时从 delta 开始并设置 TTL。用于预算/限流，不能退化为 get+set。
     */
    long increment(String key, long delta, Duration ttl);
}
