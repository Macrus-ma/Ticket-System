package com.ticket.integration;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.TopicPartition;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** Samples the database, pool and broker during a benchmark stage. */
final class CapacityProbe implements AutoCloseable {
    private final ScheduledExecutorService sampler = Executors.newScheduledThreadPool(3);
    private final TicketStack stack;
    private final ObjectNode report;
    private final Connection database;
    private final Admin kafka;
    private final List<CommitSample> commits = new ArrayList<>();
    private final long lockWaitsAtStart;
    private final long lockTimeAtStart;
    private long programPoolPending = -1;
    private long orderPoolPending = -1;
    private long kafkaLag = -1;
    private int kafkaPartitions = -1;
    private int sampleFailures;

    CapacityProbe(TicketStack stack, String orderCountQuery, ObjectNode report) throws SQLException {
        this.stack = stack;
        this.report = report;
        this.database = stack.database();
        this.lockWaitsAtStart = mysqlStatus("Innodb_row_lock_waits");
        this.lockTimeAtStart = mysqlStatus("Innodb_row_lock_time");
        this.kafka = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, stack.kafka.getBootstrapServers(),
                AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 1_000,
                AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 1_500));
        sampler.scheduleAtFixedRate(() -> sampleCommits(orderCountQuery), 0, 1, TimeUnit.SECONDS);
        sampler.scheduleWithFixedDelay(this::samplePools, 0, 2, TimeUnit.SECONDS);
        sampler.scheduleWithFixedDelay(this::sampleKafka, 0, 3, TimeUnit.SECONDS);
    }

    private void sampleCommits(String query) {
        try (var statement = database.createStatement(); var rows = statement.executeQuery(query)) {
            if (rows.next()) {
                commits.add(new CommitSample(System.currentTimeMillis(), rows.getLong(1)));
            }
        } catch (SQLException e) {
            sampleFailures++;
        }
    }

    private void samplePools() {
        programPoolPending = Math.max(programPoolPending, poolPending("program"));
        orderPoolPending = Math.max(orderPoolPending, poolPending("order"));
    }

    private long poolPending(String service) {
        try {
            var metric = stack.get(service, "/actuator/metrics/hikaricp.connections.pending", null);
            return metric.json().path("measurements").path(0).path("value").asLong(-1);
        } catch (Exception e) {
            return -1;
        }
    }

    private void sampleKafka() {
        try {
            var topic = kafka.describeTopics(List.of("order-create")).allTopicNames().get(2, TimeUnit.SECONDS);
            var offsets = topic.get("order-create").partitions().stream().collect(Collectors.toMap(
                    partition -> new TopicPartition("order-create", partition.partition()), partition -> OffsetSpec.latest()));
            kafkaPartitions = offsets.size();
            var end = kafka.listOffsets(offsets).all().get(2, TimeUnit.SECONDS);
            var group = kafka.listConsumerGroupOffsets("ticket-order-create").partitionsToOffsetAndMetadata().
                    get(2, TimeUnit.SECONDS);
            long lag = end.entrySet().stream().mapToLong(entry -> {
                var committed = group.get(entry.getKey());
                return Math.max(0, entry.getValue().offset() - (committed == null ? 0 : committed.offset()));
            }).sum();
            kafkaLag = Math.max(kafkaLag, lag);
        } catch (Exception e) {
            // Leave the metric unavailable when the broker cannot be sampled.
        }
    }

    private long mysqlStatus(String name) throws SQLException {
        try (var statement = database.createStatement(); var rows = statement.executeQuery("SHOW GLOBAL STATUS LIKE '" + name + "'")) {
            return rows.next() ? rows.getLong(2) : -1;
        }
    }

    void reportWindow(long startedAt, long endedAt, long accepted) {
        var active = commits.stream().filter(sample -> sample.millis() >= startedAt + 2_000
                && sample.millis() <= endedAt).toList();
        if (active.size() >= 2) {
            var first = active.getFirst();
            var last = active.getLast();
            double seconds = (last.millis() - first.millis()) / 1_000.0;
            long orders = last.orders() - first.orders();
            report.put("activeWindowSeconds", seconds).put("activeWindowOrders", orders).put("settledQps", orders / seconds);
        }
        commits.stream().filter(sample -> sample.orders() >= accepted).findFirst().
                ifPresent(sample -> report.put("acceptedOrdersObservedAfterMillis", sample.millis() - startedAt));
    }

    @Override
    public void close() throws Exception {
        sampler.shutdownNow();
        try (database) {
            if (!sampler.awaitTermination(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("容量采样器未停止");
            }
            report.put("mysqlGlobalRowLockWaits", mysqlStatus("Innodb_row_lock_waits") - lockWaitsAtStart).
                    put("mysqlGlobalRowLockWaitMillis", mysqlStatus("Innodb_row_lock_time") - lockTimeAtStart).
                    put("programPoolPeakPending", programPoolPending).
                    put("orderPoolPeakPending", orderPoolPending).
                    put("kafkaPartitions", kafkaPartitions).put("kafkaPeakLag", kafkaLag).
                    put("failedCommitSamples", sampleFailures);
        } finally {
            kafka.close(Duration.ofSeconds(2));
        }
    }

    private record CommitSample(long millis, long orders) {
    }
}
