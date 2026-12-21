package com.ticket.integration;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Samples the database, pool and broker during a benchmark stage. */
final class CapacityProbe implements AutoCloseable {
    private final ScheduledExecutorService sampler = Executors.newScheduledThreadPool(3);
    private final TicketStack stack;
    private final ObjectNode report;
    private final Connection database;
    private final List<CommitSample> commits = new ArrayList<>();
    private final Map<String, AtomicLong> lockWaitQueries = new ConcurrentHashMap<>();
    private final Map<String, Double> processCpuPeak = new ConcurrentHashMap<>();
    private final Map<String, Long> hikariActivePeak = new ConcurrentHashMap<>();
    private final Map<String, Long> tomcatBusyPeak = new ConcurrentHashMap<>();
    private final Map<String, TimerSnapshot> orderTimerStarts = new HashMap<>();
    private static final List<String> ORDER_TIMERS = List.of(
            "ticket.order.create.admission",
            "ticket.order.create.loadTicketUsers",
            "ticket.order.create.ticketAdmit",
            "ticket.order.create.reserve",
            "ticket.order.create.read",
            "ticket.order.create.save");
    private final long tradeQueriesAtStart;
    private final long mysqlCrudAtStart;
    private final long lockWaitsAtStart;
    private final long lockTimeAtStart;
    private long programPoolPending = -1;
    private long orderPoolPending = -1;
    private int sampleFailures;
    private final boolean resourceProbe = Boolean.getBoolean("ticket.benchmark.resourceProbe");

    CapacityProbe(TicketStack stack, String orderCountQuery, ObjectNode report) throws SQLException {
        this.stack = stack;
        this.report = report;
        this.database = stack.database();
        this.tradeQueriesAtStart = tradeStatements();
        this.mysqlCrudAtStart = crudStatements();
        this.lockWaitsAtStart = mysqlStatus("Innodb_row_lock_waits");
        this.lockTimeAtStart = mysqlStatus("Innodb_row_lock_time");
        sampler.scheduleAtFixedRate(() -> sampleCommits(orderCountQuery), 0, 1, TimeUnit.SECONDS);
        sampler.scheduleWithFixedDelay(this::samplePools, 0, 2, TimeUnit.SECONDS);
        for (String timer : ORDER_TIMERS) {
            orderTimerStarts.put(timer, readOrderTimer(timer));
        }
    }

    private TimerSnapshot readOrderTimer(String name) {
        try {
            var json = stack.get("trade", "/actuator/metrics/" + name, null).json();
            long count = -1;
            double totalTime = 0;
            for (var measurement : json.path("measurements")) {
                String statistic = measurement.path("statistic").asText();
                if ("COUNT".equals(statistic)) {
                    count = measurement.path("value").asLong();
                } else if ("TOTAL_TIME".equals(statistic)) {
                    totalTime = measurement.path("value").asDouble();
                }
            }
            return new TimerSnapshot(count, totalTime);
        } catch (Exception e) {
            return new TimerSnapshot(-1, 0);
        }
    }

    private void sampleCommits(String query) {
        try (var statement = database.createStatement(); var rows = statement.executeQuery(query)) {
            if (rows.next()) {
                commits.add(new CommitSample(System.currentTimeMillis(), rows.getLong(1)));
            }
        } catch (SQLException e) {
            sampleFailures++;
        }
        sampleLockWaitQueries();
    }

    /** 记录每秒处于 LOCK WAIT 的 SQL，用于定位真实热点而不是只凭总行锁等待猜测。 */
    private void sampleLockWaitQueries() {
        try (var statement = database.createStatement();
             var rows = statement.executeQuery("SELECT trx_query FROM information_schema.innodb_trx " +
                     "WHERE trx_state = 'LOCK WAIT' AND trx_query IS NOT NULL")) {
            while (rows.next()) {
                String query = rows.getString(1);
                if (query == null || query.isBlank()) {
                    continue;
                }
                String normalized = query.replaceAll("\\s+", " ").trim();
                if (normalized.length() > 220) {
                    normalized = normalized.substring(0, 220);
                }
                lockWaitQueries.computeIfAbsent(normalized, key -> new AtomicLong()).incrementAndGet();
            }
        } catch (SQLException ignored) {
            // 采样诊断失败不影响压测本身，其他指标仍可用于判断。
        }
    }

    private void samplePools() {
        programPoolPending = Math.max(programPoolPending, poolPending("program"));
        orderPoolPending = Math.max(orderPoolPending, poolPending("trade"));
        if (resourceProbe) {
            for (String service : List.of("program", "trade", "user", "pay", "gateway")) {
                sampleServiceResources(service);
            }
        }
    }

    private void sampleServiceResources(String service) {
        try {
            var json = stack.get(service, "/actuator/metrics/process.cpu.usage", null).json();
            double value = json.path("measurements").path(0).path("value").asDouble(-1);
            if (value >= 0) {
                processCpuPeak.merge(service, value, Double::max);
            }
        } catch (Exception ignored) {
            // 该服务未暴露指标时不影响其他采样。
        }
        try {
            var json = stack.get(service, "/actuator/metrics/hikaricp.connections.active", null).json();
            long value = json.path("measurements").path(0).path("value").asLong(-1);
            if (value >= 0) {
                hikariActivePeak.merge(service, value, Math::max);
            }
        } catch (Exception ignored) {
        }
        try {
            var json = stack.get(service, "/actuator/metrics/tomcat.threads.busy", null).json();
            long value = json.path("measurements").path(0).path("value").asLong(-1);
            if (value >= 0) {
                tomcatBusyPeak.merge(service, value, Math::max);
            }
        } catch (Exception ignored) {
        }
    }

    private long poolPending(String service) {
        try {
            var metric = stack.get(service, "/actuator/metrics/hikaricp.connections.pending", null);
            return metric.json().path("measurements").path(0).path("value").asLong(-1);
        } catch (Exception e) {
            return -1;
        }
    }

    // 按默认库统计语句增量，包含定时任务。采样连接的默认库是 ticket_user。
    private long tradeStatements() {
        try (var statement = database.createStatement();
             var rows = statement.executeQuery("""
                     SELECT SUM(COUNT_STAR) FROM performance_schema.events_statements_summary_by_digest
                     WHERE SCHEMA_NAME IN ('ticket_order_0', 'ticket_order_1')
                     AND DIGEST_TEXT REGEXP '^(SELECT|UPDATE|DELETE|INSERT)'
                     """)) {
            if (rows.next()) {
                long value = rows.getLong(1);
                return rows.wasNull() ? -1 : value;
            }
        } catch (SQLException ignored) {
            // 未开启 performance_schema 时保留不可用标记。
        }
        return -1;
    }

    private long crudStatements() throws SQLException {
        long total = 0;
        for (String counter : List.of("Com_select", "Com_insert", "Com_update", "Com_delete")) {
            long current = mysqlStatus(counter);
            if (current < 0) {
                return -1;
            }
            total += current;
        }
        return total;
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
            long endQueries = tradeStatements();
            long mysqlCrud = crudStatements();
            report.put("mysqlGlobalCrudStatements", mysqlCrudAtStart < 0 || mysqlCrud < mysqlCrudAtStart
                    ? -1 : mysqlCrud - mysqlCrudAtStart);
            report.put("tradeSqlStatements", tradeQueriesAtStart < 0 || endQueries <= tradeQueriesAtStart
                    ? -1 : endQueries - tradeQueriesAtStart);
            report.put("mysqlGlobalRowLockWaits", mysqlStatus("Innodb_row_lock_waits") - lockWaitsAtStart).
                    put("mysqlGlobalRowLockWaitMillis", mysqlStatus("Innodb_row_lock_time") - lockTimeAtStart).
                    put("programPoolPeakPending", programPoolPending).
                    put("orderPoolPeakPending", orderPoolPending).
                    put("failedCommitSamples", sampleFailures);
            ObjectNode queries = report.putObject("lockWaitQueries");
            lockWaitQueries.entrySet().stream().
                    sorted((left, right) -> Long.compare(right.getValue().get(), left.getValue().get())).
                    limit(10).
                    forEach(entry -> queries.put(entry.getKey(), entry.getValue().get()));
            if (resourceProbe) {
                report.set("processCpuPeak", stack.json.valueToTree(processCpuPeak));
                report.set("hikariActivePeak", stack.json.valueToTree(hikariActivePeak));
                report.set("tomcatBusyPeak", stack.json.valueToTree(tomcatBusyPeak));
            }
            ObjectNode stageTimers = report.putObject("orderStageTimers");
            for (String timer : ORDER_TIMERS) {
                TimerSnapshot start = orderTimerStarts.getOrDefault(timer, new TimerSnapshot(-1, 0));
                TimerSnapshot end = readOrderTimer(timer);
                long startCount = Math.max(0, start.count());
                double startTotal = start.count() < 0 ? 0 : start.totalTimeSeconds();
                long count = end.count() < 0 ? -1 : end.count() - startCount;
                double averageMs = count > 0 ? (end.totalTimeSeconds() - startTotal) * 1000.0 / count : -1;
                stageTimers.putObject(timer).put("count", count).put("averageMs", averageMs);
            }
        }
    }

    private record CommitSample(long millis, long orders) {
    }

    private record TimerSnapshot(long count, double totalTimeSeconds) {
    }
}
