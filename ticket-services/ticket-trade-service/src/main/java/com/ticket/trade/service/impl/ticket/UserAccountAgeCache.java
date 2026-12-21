package com.ticket.trade.service.impl.ticket;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 缓存用户注册时间（不可变字段），避免每次下单准入都远程查询用户服务。
 * 有界 + 短 TTL，用户服务故障时未命中的用户仍按原逻辑失败，不掩盖依赖不可用。
 */
@Component
public class UserAccountAgeCache {

    private static final Duration TTL = Duration.ofMinutes(5);
    private static final int MAX_ENTRIES = 10_000;

    private final ConcurrentHashMap<Long, Entry> entries = new ConcurrentHashMap<>();

    public Optional<LocalDateTime> getUserCreateTime(Long userId, LocalDateTime now) {
        Entry entry = entries.get(userId);
        if (entry == null) {
            return Optional.empty();
        }
        if (!entry.expiresAt().isAfter(now)) {
            entries.remove(userId, entry);
            return Optional.empty();
        }
        return Optional.of(entry.createTime());
    }

    public void put(Long userId, LocalDateTime createTime, LocalDateTime now) {
        if (userId == null || createTime == null) {
            return;
        }
        if (entries.size() >= MAX_ENTRIES && !entries.containsKey(userId)) {
            return;
        }
        entries.put(userId, new Entry(createTime, now.plus(TTL)));
    }

    private record Entry(LocalDateTime createTime, LocalDateTime expiresAt) {
    }
}
