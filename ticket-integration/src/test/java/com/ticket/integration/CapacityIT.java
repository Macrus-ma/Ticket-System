package com.ticket.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.ticket.integration.CommerceIT.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 容量压测集成测试（默认不执行，需 -Dticket.benchmark=true）：
 * 重复测量同一票档的落库吞吐，单独记录保留默认限流的节目浏览容量。
 */
@EnabledIfSystemProperty(named = "ticket.benchmark", matches = "true")
class CapacityIT {
    private static final int STOCK = 100_000;
    private static final int BROWSE_RPS = 15;
    private static final String ORDERS = "order-create";

    @TempDir(cleanup = CleanupMode.ON_SUCCESS)
    Path work;

    @Test
    @DisplayName("热门票档下单阶梯、混合请求和库存一致性")
    void measuresIndependentBuyers() throws Exception {
        Path reports = reportsDirectory();
        int seconds = Integer.getInteger("ticket.benchmark.seconds", 60);
        int repeats = Integer.getInteger("ticket.benchmark.repeats", 3);
        int selectedConcurrency = Integer.getInteger("ticket.benchmark.concurrency", 0);
        assertThat(seconds).isBetween(10, 120);
        assertThat(repeats).isBetween(1, 10);
        assertThat(selectedConcurrency).isIn(0, 8, 16, 32);
        List<Integer> levels = selectedConcurrency == 0 ? List.of(8, 16, 32) : List.of(selectedConcurrency);
        try (TicketStack stack = new TicketStack(Files.createDirectories(reports.resolve("logs-order")))) {
            boolean conditionalDeduct = Boolean.getBoolean("ticket.benchmark.conditionalDeduct");
            List<String> programArguments = new ArrayList<>(List.of(
                    "--ticket.program.stock.conditional-deduct-enabled=" + conditionalDeduct));
            int programPoolSize = Integer.getInteger("ticket.benchmark.programPoolSize", 0);
            if (programPoolSize > 0) {
                programArguments.add("--spring.datasource.hikari.maximum-pool-size=" + programPoolSize);
            }
            if (Boolean.getBoolean("ticket.benchmark.batchEnabled")) {
                programArguments.add("--ticket.program.stock.batch-enabled=true");
            }
            int batchSize = Integer.getInteger("ticket.benchmark.batchSize", 0);
            if (batchSize > 0) {
                programArguments.add("--ticket.program.stock.batch-size=" + batchSize);
            }
            int batchWorkers = Integer.getInteger("ticket.benchmark.batchWorkers", 0);
            if (batchWorkers > 0) {
                programArguments.add("--ticket.program.stock.batch-workers=" + batchWorkers);
            }
            long batchLingerMicros = Long.getLong("ticket.benchmark.batchLingerMicros", 0L);
            if (batchLingerMicros > 0) {
                programArguments.add("--ticket.program.stock.batch-linger-micros=" + batchLingerMicros);
            }
            Map<String, List<String>> serviceArguments = new HashMap<>();
            serviceArguments.put("program", programArguments);
            List<String> ticketArguments = new ArrayList<>(List.of(
                    "--ticket.ticket.quota.max-per-account=100000",
                    "--ticket.ticket.quota.max-per-id=100000"));
            int ticketPoolSize = Integer.getInteger("ticket.benchmark.ticketPoolSize", 0);
            if (ticketPoolSize > 0) {
                ticketArguments.add("--spring.datasource.hikari.maximum-pool-size=" + ticketPoolSize);
            }
            serviceArguments.put("ticket", ticketArguments);
            List<String> orderArguments = new ArrayList<>();
            int confirmTimeoutMs = Integer.getInteger("ticket.benchmark.confirmTimeoutMs", -1);
            if (confirmTimeoutMs >= 0) {
                orderArguments.add("--ticket.order.async.confirm-timeout-ms=" + confirmTimeoutMs);
            }
            int orderConsumerConcurrency = Integer.getInteger("ticket.benchmark.orderConsumerConcurrency", 0);
            if (orderConsumerConcurrency > 0) {
                orderArguments.add("--ticket.order.async.consumer-concurrency=" + orderConsumerConcurrency);
            }
            if (Boolean.getBoolean("ticket.benchmark.localComplete")) {
                orderArguments.add("--ticket.order.local-complete-enabled=true");
            }
            int orderPoolSize = Integer.getInteger("ticket.benchmark.orderPoolSize", 0);
            if (orderPoolSize > 0) {
                orderArguments.add("--ticket.sharding.maximum-pool-size=" + orderPoolSize);
            }
            if (!orderArguments.isEmpty()) {
                serviceArguments.put("order", orderArguments);
            }
            stack.start(true, false, serviceArguments);
            update(stack, "UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001");
            // 容量基线只测交易主链路吞吐与延迟，关闭会主动拒绝压测流量的风控规则；
            // 额度限制已在启动参数中调高，生产默认值不修改。
            update(stack, "UPDATE ticket_ticket.d_risk_rule SET enabled=0");
            List<Buyer> buyers = new ArrayList<>();
            for (int index = 0; index < 32; index++) {
                buyers.add(register(stack, index));
            }
            Path pool = work.resolve("buyers-capacity.csv");
            Files.write(pool, buyers.stream().map(buyer -> buyer.token() + "," + buyer.ticketUserId()).toList());
            try {
                var auth = List.of("--users-file", pool.toString());
                run(stack, reports, "warmup", 4100, 8, 15, auth, ORDERS);
                Buyer buyer = buyers.getFirst();
                run(stack, reports, "single-16", 4101, 16, 12,
                        List.of("--token", buyer.token(), "--ticket-user-ids", buyer.ticketUserId()), ORDERS);
                for (int repeat = 1; repeat <= repeats; repeat++) {
                    for (int concurrency : levels) {
                        run(stack, reports, "multi-" + concurrency + "-r" + repeat,
                                4200 + repeat * 100 + concurrency, concurrency, seconds, auth, ORDERS);
                    }
                }
                if (selectedConcurrency == 0) {
                    run(stack, reports, "mixed-32", 5400, 32, seconds, auth, "mixed");
                }
            } finally {
                Files.deleteIfExists(pool);
            }
        }
    }

    @Test
    @DisplayName("保留默认限流的单出口匿名节目浏览")
    void measuresOneExitWithDefaultLimit() throws Exception {
        Path reports = reportsDirectory();
        int seconds = Integer.getInteger("ticket.benchmark.browseSeconds", 90);
        try (TicketStack stack = new TicketStack(Files.createDirectories(reports.resolve("logs-browse")));
             ExecutorService clients = Executors.newVirtualThreadPerTaskExecutor()) {
            stack.start(true, true, Map.of());
            String route = "/api/program/programs?page=1&size=10";
            stack.get("gateway", route, null).data();
            int offered = seconds * BROWSE_RPS;
            List<Future<BrowseResponse>> requests = new ArrayList<>(offered);
            long start = System.nanoTime();
            for (int i = 0; i < offered; i++) {
                long remaining = start + i * TimeUnit.SECONDS.toNanos(1) / BROWSE_RPS - System.nanoTime();
                if (remaining > 0) {
                    TimeUnit.NANOSECONDS.sleep(remaining);
                }
                requests.add(clients.submit(() -> {
                    long sent = System.nanoTime();
                    var response = stack.sendRaw(stack.request("gateway", route, null).GET());
                    long elapsed = System.nanoTime() - sent;
                    int code = stack.json.readTree(response.body()).path("code").asInt(-1);
                    return new BrowseResponse(response.statusCode(), code, elapsed,
                            response.headers().firstValueAsLong("X-RateLimit-Limit").orElse(-1));
                }));
            }
            List<Long> successLatencies = new ArrayList<>();
            int limited = 0;
            long limit = -1;
            for (Future<BrowseResponse> request : requests) {
                BrowseResponse response = request.get();
                if (response.status() == 200 && response.code() == 0) {
                    successLatencies.add(response.nanos());
                    limit = response.limit();
                } else if (response.status() == 429 && response.code() == 42900) {
                    limited++;
                }
            }
            assertThat(successLatencies).isNotEmpty();
            successLatencies.sort(Long::compareTo);
            double p95 = successLatencies.get((int) Math.ceil(successLatencies.size() * .95) - 1) / 1_000_000.0;
            var output = stack.json.createObjectNode().
                    put("configuredLimit", limit).put("seconds", seconds).put("offered", offered).
                    put("success", successLatencies.size()).put("limited", limited).
                    put("unexpected", offered - successLatencies.size() - limited).
                    put("successQps", successLatencies.size() / (double) seconds).put("successP95Millis", p95);
            stack.json.writerWithDefaultPrettyPrinter().writeValue(reports.resolve("browse-one-exit.json").toFile(), output);
            assertThat(output.path("unexpected").asInt()).isZero();
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "ticket.benchmark.read", matches = "true")
    @DisplayName("节目读接口高并发容量阶梯")
    void measuresReadCapacity() throws Exception {
        Path reports = reportsDirectory();
        int seconds = Integer.getInteger("ticket.benchmark.readSeconds", 30);
        assertThat(seconds).isBetween(10, 120);
        String[] levels = System.getProperty("ticket.benchmark.readConcurrency", "20,50,100").split(",");
        try (TicketStack stack = new TicketStack(Files.createDirectories(reports.resolve("logs-read")))) {
            stack.start(true, false, Map.of());
            stack.get("gateway", "/api/program/programs?page=1&size=10", null).data();
            for (String level : levels) {
                int concurrency = Integer.parseInt(level.trim());
                assertThat(concurrency).isBetween(1, 2000);
                String stage = "read-programs-" + concurrency;
                Path report = reports.resolve(stage + ".json");
                var command = new ArrayList<>(List.of(TicketStack.javaExecutable(),
                        TicketStack.ROOT.resolve("tools/loadtest/LoadTest.java").toString(),
                        "--scenario", "read-programs", "--base-url", stack.url("gateway"),
                        "--concurrency", String.valueOf(concurrency), "--duration-seconds", String.valueOf(seconds),
                        "--timeout-ms", "3000", "--output-json", report.toString()));
                Process load = new ProcessBuilder(command).redirectErrorStream(true).
                        redirectOutput(reports.resolve(stage + ".log").toFile()).start();
                try {
                    assertThat(load.waitFor(seconds + 45L, TimeUnit.SECONDS)).as("读压测超时 %s", stage).isTrue();
                    assertThat(load.exitValue()).as("读压测启动失败 %s，日志见 %s", stage, reports).isLessThanOrEqualTo(1);
                } finally {
                    load.destroyForcibly();
                }
                var result = stack.json.readTree(report.toFile()).path("result");
                assertThat(result.path("totalRequests").asLong()).as(stage).isPositive();
                assertThat(result.path("successRate").asDouble()).as(stage + " " + result).isGreaterThanOrEqualTo(0.99);
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "ticket.benchmark.ticket", matches = "true")
    @DisplayName("票夹与电子票二维码读容量")
    void measuresTicketReadCapacity() throws Exception {
        Path reports = reportsDirectory();
        int seconds = Integer.getInteger("ticket.benchmark.ticketSeconds", 20);
        int concurrency = Integer.getInteger("ticket.benchmark.ticketConcurrency", 20);
        assertThat(seconds).isBetween(10, 120);
        assertThat(concurrency).isBetween(1, 500);
        int ticketCount = Integer.getInteger("ticket.benchmark.ticketCount", 8);
        try (TicketStack stack = new TicketStack(Files.createDirectories(reports.resolve("logs-ticket-read")))) {
            stack.start(true, false, Map.of("ticket", List.of(
                    "--ticket.ticket.quota.max-per-account=100000",
                    "--ticket.ticket.quota.max-per-id=100000")));
            update(stack, "UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001");
            update(stack, "UPDATE ticket_ticket.d_risk_rule SET enabled=0");
            Buyer buyer = register(stack, 1);
            List<String> ticketCodes = new ArrayList<>();
            for (int index = 0; index < ticketCount; index++) {
                var created = stack.post("gateway", "/api/order/orders", buyer.token(), Map.of(
                        "programId", "1001", "showTimeId", "3001", "categoryId", "2001", "quantity", 1,
                        "ticketUserIds", List.of(buyer.ticketUserId()), "clientToken", UUID.randomUUID().toString(),
                        "seatMode", "NONE"));
                String order = created.data().path("orderNumber").asText();
                String outOrderNo = stack.post("gateway", "/api/order/orders/" + order + "/pay",
                        buyer.token(), Map.of()).data().path("outOrderNo").asText();
                stack.post("gateway", "/api/pay/callback/mock", buyer.token(), Map.of(
                        "outOrderNo", outOrderNo, "amount", 680, "tradeNumber", "CAP-" + order)).data();
                awaitRow(stack, "1", "SELECT COUNT(*) FROM ticket_ticket.d_ticket WHERE order_number='" + order + "'");
                ticketCodes.add(scalar(stack, "SELECT ticket_code FROM ticket_ticket.d_ticket WHERE order_number='" + order + "'"));
            }
            String ticket = ticketCodes.getFirst();
            measureTicketEndpoint(stack, reports, "ticket-list", "/api/ticket/tickets?page=1&size=10",
                    buyer.token(), concurrency, seconds);
            measureTicketEndpoint(stack, reports, "ticket-detail", "/api/ticket/tickets/" + ticket,
                    buyer.token(), concurrency, seconds);
            measureTicketEndpoint(stack, reports, "ticket-qrcode", "/api/ticket/tickets/" + ticket + "/qrcode",
                    buyer.token(), concurrency, seconds);
            measureTicketEndpoint(stack, reports, "ticket-refund-quote",
                    "/api/ticket/tickets/" + ticket + "/refund-quote", buyer.token(), concurrency, seconds);
            measureTicketEndpoint(stack, reports, "ticket-change-options",
                    "/api/ticket/tickets/" + ticket + "/change-options", buyer.token(), concurrency, seconds);
        }
    }

    private void measureTicketEndpoint(TicketStack stack, Path reports, String name, String path, String token,
                                       int concurrency, int seconds) throws Exception {
        Queue<Long> successLatencies = new ConcurrentLinkedQueue<>();
        AtomicLong total = new AtomicLong();
        AtomicLong success = new AtomicLong();
        Map<String, AtomicLong> failures = new ConcurrentHashMap<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        try (ExecutorService clients = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> tasks = new ArrayList<>();
            for (int worker = 0; worker < concurrency; worker++) {
                tasks.add(clients.submit(() -> {
                    while (System.nanoTime() < deadline) {
                        long start = System.nanoTime();
                        try {
                            var response = stack.sendRaw(stack.request("gateway", path, token).GET());
                            total.incrementAndGet();
                            int code = stack.json.readTree(response.body()).path("code").asInt(-1);
                            if (response.statusCode() == 200 && code == 0) {
                                success.incrementAndGet();
                                successLatencies.add(System.nanoTime() - start);
                            } else {
                                failures.computeIfAbsent("http=" + response.statusCode() + ",code=" + code,
                                        key -> new AtomicLong()).incrementAndGet();
                            }
                        } catch (Exception e) {
                            total.incrementAndGet();
                            failures.computeIfAbsent("exception=" + e.getClass().getSimpleName(),
                                    key -> new AtomicLong()).incrementAndGet();
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> task : tasks) {
                task.get();
            }
        }
        List<Long> sorted = successLatencies.stream().sorted().toList();
        double successRate = total.get() == 0 ? 0 : success.get() / (double) total.get();
        var failureSummary = stack.json.createObjectNode();
        failures.forEach((key, count) -> failureSummary.put(key, count.get()));
        var output = stack.json.createObjectNode().
                put("endpoint", name).put("concurrency", concurrency).put("seconds", seconds).
                put("total", total.get()).put("success", success.get()).put("successRate", successRate).
                put("successQps", success.get() / (double) seconds).
                put("p50Millis", percentileMillis(sorted, 0.50)).
                put("p95Millis", percentileMillis(sorted, 0.95)).
                put("p99Millis", percentileMillis(sorted, 0.99));
        output.set("failures", failureSummary);
        stack.json.writerWithDefaultPrettyPrinter().writeValue(reports.resolve(name + "-" + concurrency + ".json").toFile(), output);
        assertThat(successRate).as(name + " " + output).isGreaterThanOrEqualTo(0.99);
    }

    private double percentileMillis(List<Long> sortedNanos, double percentile) {
        if (sortedNanos.isEmpty()) {
            return -1;
        }
        int index = (int) Math.ceil(sortedNanos.size() * percentile) - 1;
        return sortedNanos.get(Math.max(0, Math.min(index, sortedNanos.size() - 1))) / 1_000_000.0;
    }

    private Path reportsDirectory() throws Exception {
        String label = System.getProperty("ticket.benchmark.label", "local");
        assertThat(label).matches("[a-zA-Z0-9_-]+");
        return Files.createDirectories(Path.of("target", "capacity", label)).toAbsolutePath().normalize();
    }

    private record BrowseResponse(int status, int code, long nanos, long limit) {
    }

    private void run(TicketStack stack, Path reports, String stage, int category, int concurrency,
                     int seconds, List<String> auth, String scenario) throws Exception {
        update(stack, """
                INSERT INTO ticket_program.d_ticket_category
                (id,program_id,show_time_id,name,price,total_stock,remain_stock)
                VALUES (%d,1001,3001,'%s',680,%d,%d)
                """.formatted(category, stage, STOCK, STOCK));
        Path report = reports.resolve(stage + ".json");
        var command = new ArrayList<>(List.of(TicketStack.javaExecutable(),
                TicketStack.ROOT.resolve("tools/loadtest/LoadTest.java").toString(), "--scenario", scenario,
                "--base-url", stack.url("gateway"), "--program-id", "1001", "--show-time-id", "3001",
                "--category-id", String.valueOf(category), "--concurrency", String.valueOf(concurrency),
                "--duration-seconds", String.valueOf(seconds), "--timeout-ms", "6000", "--settlement-timeout-ms", "15000",
                "--output-json", report.toString()));
        command.addAll(auth);
        var confirmation = stack.json.createObjectNode();
        String items = IntStream.range(0, 8).mapToObj(shard -> """
                SELECT order_number FROM ticket_order_%d.d_order_item_%d WHERE category_id=%d
                """.formatted(shard / 4, shard % 4, category)).collect(Collectors.joining(" UNION ALL "));
        var probe = new CapacityProbe(stack, "SELECT COUNT(*) FROM (" + items + ") orders", confirmation);
        try (probe) {
            Process load = new ProcessBuilder(command).redirectErrorStream(true).
                    redirectOutput(reports.resolve(stage + ".log").toFile()).start();
            try {
                assertThat(load.waitFor(seconds + 45L, TimeUnit.SECONDS)).as("压测超时 %s", stage).isTrue();
                assertThat(load.exitValue()).as("压测启动失败 %s，日志见 %s", stage, reports).isLessThanOrEqualTo(1);
            } finally {
                load.destroyForcibly();
            }
        }
        var result = stack.json.readTree(report.toFile()).path("result");
        long accepted = result.path("successesByScenario").path(ORDERS).asLong();
        assertThat(accepted).as(result.toString()).isPositive();
        String orderCheck = "SELECT CONCAT(COUNT(*),':',COUNT(DISTINCT order_number)) FROM (" + items + ") orders";
        String stockCheck = """
                SELECT CONCAT(SUM(type=1),':',COALESCE(SUM(type=2),0),':',
                    (SELECT remain_stock FROM ticket_program.d_ticket_category WHERE id=%d))
                FROM ticket_program.d_stock_log WHERE category_id=%d
                """.formatted(category, category);
        // 高吞吐场景下需要等待在途请求或失败补偿把库存流水与订单最终对齐，再核对一致性。
        TicketStack.await("压测落库 " + stage, Duration.ofSeconds(120),
                () -> {
                    long orders = readCount(stack, orderCheck);
                    String stock;
                    try {
                        stock = scalar(stack, stockCheck);
                    } catch (SQLException e) {
                        throw new IllegalStateException(e);
                    }
                    String[] stockValues = stock.split(":");
                    long deductedTotal = Long.parseLong(stockValues[0]);
                    long releasedTotal = Long.parseLong(stockValues[1]);
                    return orders >= accepted && orders == deductedTotal - releasedTotal;
                });
        String orderCounts = scalar(stack, orderCheck);
        String stockCounts = scalar(stack, stockCheck);
        String[] values = stockCounts.split(":");
        long deducted = Long.parseLong(values[0]);
        long released = Long.parseLong(values[1]);
        assertThat(orderCounts).as(stage).isEqualTo(deducted - released + ":" + (deducted - released));
        assertThat(Long.parseLong(values[2])).as(stage).isEqualTo(STOCK - deducted + released);
        String unmatched = """
                SELECT COUNT(*) FROM (%s) orders
                LEFT JOIN ticket_program.d_stock_log deduction
                    ON deduction.order_number=orders.order_number AND deduction.category_id=%d AND deduction.type=1
                LEFT JOIN ticket_program.d_stock_log release_log
                    ON release_log.order_number=orders.order_number AND release_log.type=2
                WHERE deduction.id IS NULL OR release_log.id IS NOT NULL
                """.formatted(items, category);
        assertThat(scalar(stack, unmatched)).as(stage).isEqualTo("0");
        long orders = Long.parseLong(orderCounts.split(":")[0]);
        long start = result.path("startedAtEpochMillis").asLong();
        probe.reportWindow(start, start + seconds * 1_000L, accepted);
        String outboxItems = IntStream.range(0, 8).mapToObj(shard -> """
                SELECT COUNT(*) AS pending FROM ticket_order_%d.d_order_event_%d
                WHERE deleted=0 AND status IN (0,1,4)
                """.formatted(shard / 4, shard % 4)).collect(Collectors.joining(" UNION ALL "));
        long outboxPending = Long.parseLong(scalar(stack,
                "SELECT COALESCE(SUM(pending),0) FROM (" + outboxItems + ") pending_events"));
        confirmation.put("accepted", accepted).put("orders", orders).put("deducted", deducted).
                put("released", released).put("remaining", Long.parseLong(values[2])).
                put("outboxPending", outboxPending);
        stack.json.writerWithDefaultPrettyPrinter().writeValue(reports.resolve(stage + "-db.json").toFile(), confirmation);
    }

    private long readCount(TicketStack stack, String query) {
        try {
            return Long.parseLong(scalar(stack, query).split(":")[0]);
        } catch (SQLException e) {
            // 轮询断言期间的数据库查询失败直接让压测校验失败，而不是静默吞掉
            throw new IllegalStateException(e);
        }
    }
}
