package com.ticket.agent.support;

import com.ticket.agent.application.cache.AgentKvStore;
import com.ticket.agent.application.cache.AgentKvStoreException;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单测用内存键值存储：支持过期语义与“模拟 Redis 故障”，不依赖真实中间件。
 */
public class InMemoryAgentKvStore implements AgentKvStore {

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    private volatile boolean available = true;

    public void setAvailable(boolean available) {
        this.available = available;
    }

    @Override
    public Optional<String> get(String key) {
        ensureAvailable();
        Entry entry = entries.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (entry.expiresAt <= System.currentTimeMillis()) {
            entries.remove(key);
            return Optional.empty();
        }
        return Optional.of(entry.value);
    }

    @Override
    public void set(String key, String value, Duration ttl) {
        ensureAvailable();
        entries.put(key, new Entry(value, System.currentTimeMillis() + ttl.toMillis()));
    }

    @Override
    public boolean setIfAbsent(String key, String value, Duration ttl) {
        ensureAvailable();
        long now = System.currentTimeMillis();
        Entry created = new Entry(value, now + ttl.toMillis());
        Entry existing = entries.compute(key, (ignored, current) ->
                current == null || current.expiresAt <= now ? created : current);
        return existing == created;
    }

    @Override
    public Optional<String> take(String key) {
        ensureAvailable();
        Entry entry = entries.remove(key);
        if (entry == null || entry.expiresAt <= System.currentTimeMillis()) {
            return Optional.empty();
        }
        return Optional.of(entry.value);
    }

    @Override
    public void delete(String key) {
        ensureAvailable();
        entries.remove(key);
    }

    @Override
    public long increment(String key, long delta, Duration ttl) {
        ensureAvailable();
        long now = System.currentTimeMillis();
        Entry updated = entries.compute(key, (ignored, current) -> {
            long value = current == null || current.expiresAt <= now
                    ? delta : Long.parseLong(current.value) + delta;
            long expiresAt = current == null || current.expiresAt <= now
                    ? now + ttl.toMillis() : current.expiresAt;
            return new Entry(Long.toString(value), expiresAt);
        });
        return Long.parseLong(updated.value);
    }

    private void ensureAvailable() {
        if (!available) {
            throw new AgentKvStoreException("模拟缓存不可用", new IllegalStateException("unavailable"));
        }
    }

    private record Entry(String value, long expiresAt) {
    }
}
