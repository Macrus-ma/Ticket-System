package com.ticket.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.ticket.integration.CommerceIT.scalar;
import static com.ticket.integration.CommerceIT.update;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 通知投递域容量基准（默认不执行，需 -Dticket.benchmark=true）。
 * 端到端 outbox→MQ→通知→投递冒烟由 CommerceIT 覆盖；这里隔离交易与 MQ 端耗时，
 * 实际测量 dispatcher 在可配置 Mock 延迟下的并发吞吐与完成时延分布。
 */
@EnabledIfSystemProperty(named = "ticket.benchmark", matches = "true")
class NotificationCapacityIT {

    private static final long ANCHOR_NOTIFICATION_ID = 1L;

    private static final LocalDateTime FAR_FUTURE = LocalDateTime.of(2099, 1, 1, 0, 0);

    @Test
    @DisplayName("通知投递域容量：Mock 供应商延迟下的并发吞吐与时延")
    void measuresDeliveryCapacity() throws Exception {
        int tasks = Integer.getInteger("ticket.benchmark.notification.tasks", 5000);
        long latencyMs = Long.getLong("ticket.benchmark.notification.latencyMs", 20L);
        int rounds = Integer.getInteger("ticket.benchmark.notification.rounds", 3);
        String[] levels = System.getProperty("ticket.benchmark.notification.concurrencies", "1,16").split(",");
        assertThat(tasks).isBetween(100, 20000);
        assertThat(rounds).isBetween(1, 5);
        Path reports = reportsDirectory();
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode root = mapper.createObjectNode();
        root.put("label", System.getProperty("ticket.benchmark.label", "local"));
        root.put("tasks", tasks);
        root.put("mockLatencyMs", latencyMs);
        root.put("rounds", rounds);
        ArrayNode results = root.putArray("results");
        for (String level : levels) {
            int concurrency = Integer.parseInt(level.trim());
            assertThat(concurrency).isBetween(1, 64);
            Map<String, List<String>> serviceArguments = Map.of("notification", List.of(
                    "--ticket.notification.channels.mock-latency-ms=" + latencyMs,
                    "--ticket.notification.delivery.concurrency=" + concurrency,
                    "--ticket.notification.delivery.batch-size=" + tasks,
                    "--ticket.notification.delivery.dispatch-interval-ms=100",
                    "--ticket.notification.delivery.claim-seconds=300",
                    "--logging.level.com.ticket.notification.infrastructure.channel=WARN"));
            Path logs = Files.createDirectories(reports.resolve("logs-notification-" + concurrency));
            try (TicketStack stack = new TicketStack(logs)) {
                stack.startWithNotificationBenchmark(serviceArguments);
                for (int round = 1; round <= rounds; round++) {
                    results.add(mapper.valueToTree(runRound(stack, concurrency, round, tasks, latencyMs)));
                }
            }
        }
        Path reportPath = reports.resolve("notification-delivery-capacity.json");
        mapper.writerWithDefaultPrettyPrinter().writeValue(reportPath.toFile(), root);
        System.out.println("通知投递容量基准报告: " + reportPath);
    }

    private RoundResult runRound(TicketStack stack, int concurrency, int round, int tasks, long latencyMs)
            throws Exception {
        seedDeliveries(stack, concurrency, round, tasks);
        LocalDateTime baseline = LocalDateTime.now();
        long startedNanos = System.nanoTime();
        update(stack, "UPDATE ticket_notification.d_notification_delivery SET next_retry_at=NOW(3) WHERE status=0");
        TicketStack.await("通知投递完成 concurrency=" + concurrency + " round=" + round, Duration.ofMinutes(10), () -> {
            try {
                return countSent(stack) == tasks;
            } catch (SQLException e) {
                return false;
            }
        });
        long elapsedNanos = System.nanoTime() - startedNanos;
        List<Long> latencies = sentLatencies(stack, baseline);
        assertThat(latencies).hasSize(tasks);
        Collections.sort(latencies);
        double p50 = percentileMillis(latencies, .50);
        double p95 = percentileMillis(latencies, .95);
        double p99 = percentileMillis(latencies, .99);
        double throughput = tasks / (elapsedNanos / 1_000_000_000.0);
        System.out.printf("通知投递基准 concurrency=%d round=%d throughput=%.2f/s p50=%.2fms p95=%.2fms p99=%.2fms%n",
                concurrency, round, throughput, p50, p95, p99);
        return new RoundResult(concurrency, round, tasks, latencyMs, throughput,
                elapsedNanos / 1_000_000.0, p50, p95, p99);
    }

    private void seedDeliveries(TicketStack stack, int concurrency, int round, int tasks) throws SQLException {
        try (Connection connection = stack.database()) {
            connection.setAutoCommit(false);
            try (PreparedStatement clearDeliveries = connection.prepareStatement(
                    "DELETE FROM ticket_notification.d_notification_delivery");
                 PreparedStatement clearNotifications = connection.prepareStatement(
                         "DELETE FROM ticket_notification.d_notification");
                 PreparedStatement anchor = connection.prepareStatement("""
                         INSERT INTO ticket_notification.d_notification
                         (id, event_id, user_id, type, title, content, order_number, biz_no, occurred_at)
                         VALUES (?, ?, 1, 'TICKET_ISSUED', '容量基准', '容量基准', '', '', NOW())
                         """);
                 PreparedStatement insert = connection.prepareStatement("""
                         INSERT INTO ticket_notification.d_notification_delivery
                         (id, notification_id, event_id, user_id, channel, recipient, title, content, status,
                          attempts, next_retry_at, create_time)
                         VALUES (?, ?, ?, 1, 'EMAIL', ?, '容量基准', '容量基准', 0, 0, ?, NOW())
                         """)) {
                clearDeliveries.executeUpdate();
                clearNotifications.executeUpdate();
                anchor.setLong(1, ANCHOR_NOTIFICATION_ID);
                anchor.setString(2, "BENCHMARK-ANCHOR");
                anchor.executeUpdate();
                long baseId = 1_000_000_000_000_000_000L + concurrency * 100_000_000L + round * 100_000L;
                for (int index = 0; index < tasks; index++) {
                    insert.setLong(1, baseId + index + 1);
                    insert.setLong(2, ANCHOR_NOTIFICATION_ID);
                    insert.setString(3, "BENCH-C" + concurrency + "-R" + round + "-" + index);
                    insert.setString(4, "bench-" + index + "@mock.tickets.local");
                    insert.setObject(5, FAR_FUTURE);
                    insert.addBatch();
                    if ((index + 1) % 1000 == 0) {
                        insert.executeBatch();
                    }
                }
                insert.executeBatch();
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            }
        }
    }

    private long countSent(TicketStack stack) throws SQLException {
        return Long.parseLong(scalar(stack,
                "SELECT COUNT(*) FROM ticket_notification.d_notification_delivery WHERE status = 1"));
    }

    private List<Long> sentLatencies(TicketStack stack, LocalDateTime baseline) throws SQLException {
        List<Long> latencies = new ArrayList<>();
        try (Connection connection = stack.database();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT sent_at FROM ticket_notification.d_notification_delivery WHERE status = 1");
             ResultSet resultSet = statement.executeQuery()) {
            while (resultSet.next()) {
                LocalDateTime sentAt = resultSet.getObject(1, LocalDateTime.class);
                latencies.add(Math.max(0L, Duration.between(baseline, sentAt).toNanos()));
            }
        }
        return latencies;
    }

    private double percentileMillis(List<Long> sortedNanos, double percentile) {
        int index = Math.min(sortedNanos.size() - 1,
                Math.max(0, (int) Math.ceil(sortedNanos.size() * percentile) - 1));
        return sortedNanos.get(index) / 1_000_000.0;
    }

    private Path reportsDirectory() throws Exception {
        String label = System.getProperty("ticket.benchmark.label", "local");
        assertThat(label).matches("[a-zA-Z0-9_-]+");
        return Files.createDirectories(Path.of("target", "capacity", label)).toAbsolutePath().normalize();
    }

    private record RoundResult(
            int concurrency,
            int round,
            int tasks,
            long mockLatencyMs,
            double throughputPerSecond,
            double elapsedMs,
            double p50Ms,
            double p95Ms,
            double p99Ms
    ) {
    }
}
