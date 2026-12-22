package com.ticket.common.core.util;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class SnowflakeIdGeneratorTest {

    private static final long NOW = 1800000000000L;

    @Test
    void millionUsersAreStrictlyIncreasingAndEvenlyDistributed() {
        var ids = new SnowflakeIdGenerator(7, System::currentTimeMillis);
        int[] counts = new int[8];
        long previous = 0;
        for (int i = 0; i < 1_000_000; i++) {
            long id = ids.nextUserId();
            assertTrue(id > previous);
            counts[(int) (id & 7)]++;
            previous = id;
        }
        for (int count : counts) {
            assertEquals(125_000, count);
        }
    }

    @Test
    void sparseRegistrationsRotateIndependentlyOfOtherIds() {
        var now = new AtomicLong(NOW);
        var ids = new SnowflakeIdGenerator(1, now::get);
        for (int i = 0; i < 500; i++) {
            now.addAndGet(1000);
            assertEquals(0, ids.nextId() & 4095);
            assertEquals(i % 8 == 0 ? 8 : i % 8, ids.nextUserId() & 4095);
        }
    }

    @Test
    void handlesRollbackAndSequenceExhaustionWithoutLosingBucket() {
        var now = new AtomicLong(NOW);
        var ids = new SnowflakeIdGenerator(0, () -> now.getAndUpdate(t -> t < NOW ? t + 1 : t));
        long first = ids.nextUserId();
        now.set(NOW - 2);
        assertEquals(first + 1, ids.nextId());
        for (int i = 2; i < 4096; i++) {
            assertEquals(first + i, ids.nextId());
        }
        var calls = new AtomicLong();
        var overflow = new SnowflakeIdGenerator(0, () -> NOW + calls.getAndIncrement() / 4097);
        assertEquals(first, overflow.nextUserId());
        for (int i = 1; i <= 4095; i++) {
            overflow.nextId();
        }
        assertEquals(first + (1L << 22) + 1, overflow.nextUserId());
        assertEquals(first + (1L << 22) + 2, overflow.nextId());
    }

    @Test
    void concurrentMixedAllocationsDoNotCollide() throws Exception {
        var ids = new SnowflakeIdGenerator(2, System::currentTimeMillis);
        long[] values = new long[80_000];
        try (var pool = Executors.newFixedThreadPool(8)) {
            var jobs = IntStream.range(0, 8).mapToObj(worker -> pool.submit(() -> {
                for (int i = worker; i < values.length; i += 8) {
                    values[i] = worker % 2 == 0 ? ids.nextId() : ids.nextUserId();
                }
            })).toList();
            for (var job : jobs) {
                job.get();
            }
        }
        assertEquals(values.length, Arrays.stream(values).distinct().count());
    }

    @Test
    void acceptsExplicitWorkerAndPreservesConfigurationFallback() {
        assertEquals(42, SnowflakeIdGenerator.resolveWorkerId(" 42 "));
        assertEquals(1, SnowflakeIdGenerator.resolveWorkerId("invalid"));
        assertEquals(SnowflakeIdGenerator.resolveWorkerId(null), SnowflakeIdGenerator.resolveWorkerId(" "));
    }

    @Test
    void keepsTimeWorkerAndOrderSuffix() {
        var ids = new SnowflakeIdGenerator(1023, () -> NOW);
        long userId = ids.nextUserId();
        assertNotEquals(new SnowflakeIdGenerator(0, () -> NOW).nextUserId(), userId);
        assertEquals(1023, (userId >> 12) & 1023);
        assertEquals(LocalDateTime.ofInstant(Instant.ofEpochMilli(NOW), ZoneId.systemDefault()),
                SnowflakeIdGenerator.toLocalDateTime(userId));
        assertEquals(Long.toString(userId + 1), ids.nextIdString());
        assertEquals((userId + 2) + "0005", ids.nextOrderNumber(120005L));
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(-1, () -> NOW));
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(1024, () -> NOW));
        assertNotNull(SnowflakeIdGenerator.getInstance());
    }
}
