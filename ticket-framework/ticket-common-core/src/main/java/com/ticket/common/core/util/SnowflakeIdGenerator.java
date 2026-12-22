package com.ticket.common.core.util;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.function.LongSupplier;

/**
 * 雪花算法 ID 生成器（41 位时间戳 + 10 位工作节点 + 12 位序列）。
 * 工作节点 ID 从环境变量 TICKET_WORKER_ID 读取，容器部署时每个实例必须不同。
 */
public final class SnowflakeIdGenerator {

    private static final long EPOCH = 1704067200000L; // 2024-01-01T00:00:00Z
    private static final long WORKER_ID_BITS = 10L;
    private static final long SEQUENCE_BITS = 12L;
    private static final long MAX_WORKER_ID = ~(-1L << WORKER_ID_BITS);
    private static final long MAX_SEQUENCE = ~(-1L << SEQUENCE_BITS);
    private static final long WORKER_ID_SHIFT = SEQUENCE_BITS;
    private static final long TIMESTAMP_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS;

    private static final long USER_BUCKET_MASK = 7L;
    private static final SnowflakeIdGenerator INSTANCE =
            new SnowflakeIdGenerator(resolveWorkerId(System.getenv("TICKET_WORKER_ID")), System::currentTimeMillis);

    private final long workerId;
    private final LongSupplier clock;
    private long nextUserBucket;
    private long lastTimestamp = -1L;
    private long sequence = 0L;

    SnowflakeIdGenerator(long workerId, LongSupplier clock) {
        if (workerId < 0 || workerId > MAX_WORKER_ID) {
            throw new IllegalArgumentException("TICKET_WORKER_ID 必须在 0~" + MAX_WORKER_ID + " 之间");
        }
        this.workerId = workerId;
        this.clock = clock;
    }

    public static SnowflakeIdGenerator getInstance() {
        return INSTANCE;
    }

    public synchronized long nextId() {
        return allocate(-1);
    }

    /** 交易的 2 库 × 4 表使用最低三位，注册序号独立于毫秒和普通业务发号轮转。 */
    public synchronized long nextUserId() {
        long id = allocate(nextUserBucket);
        nextUserBucket = (nextUserBucket + 1) & USER_BUCKET_MASK;
        return id;
    }

    private long allocate(long bucket) {
        long timestamp = waitUntil(lastTimestamp);
        long candidate = timestamp == lastTimestamp ? sequence + 1 : 0;
        if (bucket >= 0) {
            // 只向前对齐，避免改写低位后与同毫秒内已发出的普通 ID 重复。
            candidate += (bucket - candidate) & USER_BUCKET_MASK;
        }
        if (candidate > MAX_SEQUENCE) {
            timestamp = waitUntil(lastTimestamp + 1);
            candidate = Math.max(0L, bucket);
        }
        sequence = candidate;
        lastTimestamp = timestamp;
        return ((timestamp - EPOCH) << TIMESTAMP_SHIFT) | (workerId << WORKER_ID_SHIFT) | sequence;
    }

    public String nextIdString() {
        return Long.toString(nextId());
    }

    /** 订单号：雪花 ID + 用户 ID 后四位，便于人工排查，同时保持全局唯一 */
    public String nextOrderNumber(Long userId) {
        String userSuffix = String.format("%04d", Math.abs(userId % 10000));
        return nextId() + userSuffix;
    }

    private long waitUntil(long target) {
        long timestamp = clock.getAsLong();
        while (timestamp < target) {
            Thread.onSpinWait();
            timestamp = clock.getAsLong();
        }
        return timestamp;
    }

    static long resolveWorkerId(String value) {
        if (value == null || value.isBlank()) {
            value = System.getProperty("ticket.worker-id", "1");
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            // 配置写错时退回默认节点 1：优先保证能启动，节点冲突问题由部署方核对环境变量解决
            return 1L;
        }
    }

    public static LocalDateTime toLocalDateTime(long snowflakeId) {
        long timestamp = (snowflakeId >> TIMESTAMP_SHIFT) + EPOCH;
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(timestamp), ZoneId.systemDefault());
    }
}
