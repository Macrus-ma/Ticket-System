package com.ticket.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import com.fasterxml.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.net.URI;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.ticket.integration.CommerceIT.register;
import static com.ticket.integration.CommerceIT.scalar;
import static com.ticket.integration.CommerceIT.update;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 大批量热点库存争抢压测（默认不执行，需 -Dticket.benchmark.highConcurrency=true）：
 * <ul>
 *     <li>突发争抢：64~256 个独立买家同时抢 8~32 张票，记录受理延迟、失败码、吞吐与库存/订单一致性；</li>
 *     <li>持续高压：复用同一批独立账号，用真实 LoadTest 以 128 并发持续下单，记录成功 QPS 与 p50/p95/p99。</li>
 * </ul>
 * 为了让结果聚焦库存热点锁与下游容量，关闭网关限流、风控规则，并临时调高实名额度；这与历史
 * CapacityIT 的容量口径一致，不能当作生产默认限购下的成功率。
 */
@EnabledIfSystemProperty(named = "ticket.benchmark.highConcurrency", matches = "true")
class HighConcurrencyContentionIT {

    private static final String ORDERS = "/api/order/orders";

    @TempDir(cleanup = CleanupMode.ON_SUCCESS)
    Path work;

    @Test
    @DisplayName("64~256 买家争抢少量库存与 128 并发持续下单")
    void measuresLargeScaleContention() throws Exception {
        int maxBuyers = Integer.getInteger("ticket.benchmark.hc.buyers", 256);
        int repeats = Integer.getInteger("ticket.benchmark.hc.repeats", 3);
        int sustainedSeconds = Integer.getInteger("ticket.benchmark.hc.seconds", 30);
        String sustainedThreads = System.getProperty("ticket.benchmark.hc.threads", "128,256");
        assertThat(maxBuyers).isBetween(64, 512);
        assertThat(repeats).isBetween(1, 5);
        assertThat(sustainedSeconds).isBetween(10, 120);

        Path reports = reportsDirectory();
        try (TicketStack stack = new TicketStack(Files.createDirectories(reports.resolve("logs")))) {
            stack.start(true, false, Map.of("trade", List.of(
                    "--ticket.ticket.quota.max-per-account=100000",
                    "--ticket.ticket.quota.max-per-id=100000")));
            update(stack, "UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001");
            // 与 CapacityIT 同口径：关闭会主动拒绝压测流量的风控规则，限流已在网关启动参数关闭
            update(stack, "UPDATE ticket_order_0.d_risk_rule SET enabled=0");

            List<CommerceIT.Buyer> buyers = new ArrayList<>(maxBuyers);
            for (int index = 0; index < maxBuyers; index++) {
                buyers.add(register(stack, index));
            }
            Path users = work.resolve("buyers-high-concurrency.csv");
            Files.write(users, buyers.stream().
                    map(buyer -> buyer.token() + "," + buyer.ticketUserId()).toList());

            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("generatedAt", LocalDateTime.now().toString());
            summary.put("maxBuyers", maxBuyers);
            summary.put("repeats", repeats);
            summary.put("scope", "关闭网关限流与风控规则、临时调高实名额度；仅测库存热点与交易主链路");
            List<Map<String, Object>> bursts = new ArrayList<>();
            int nextCategory = 61000;
            for (StockLevel level : stockLevels(maxBuyers)) {
                for (int repeat = 1; repeat <= repeats; repeat++) {
                    int categoryId = nextCategory++;
                    insertCategory(stack, categoryId, "hc-" + level.buyers() + "-" + level.stock() + "-r" + repeat,
                            level.stock());
                    BurstResult result = burst(stack, buyers.subList(0, level.buyers()), categoryId);
                    Consistency consistency = awaitConsistency(stack, categoryId, result.accepted(), level.stock());
                    Map<String, Object> row = burstReport("burst-" + level.buyers() + "-buyers-"
                                    + level.stock() + "-tickets-r" + repeat, level, repeat, result, consistency);
                    bursts.add(row);
                    writeReport(stack, reports.resolve(row.get("stage") + ".json"), row);
                    System.out.printf("HC burst %s accepted=%d/%d stock=%d p95=%.1fms p99=%.1fms other=%d%n",
                            row.get("stage"), result.accepted(), result.total(), level.stock(),
                            result.allP95Millis(), result.allP99Millis(), result.otherFailures());
                }
            }
            summary.put("bursts", bursts);

            URI gateway = URI.create(stack.url("gateway"));
            List<Map<String, Object>> sustainedReports = new ArrayList<>();
            for (String threadText : sustainedThreads.split(",")) {
                int threads = Integer.parseInt(threadText.trim());
                assertThat(threads).isBetween(64, maxBuyers);
                int sustainedCategory = nextCategory++;
                int sustainedStock = 500_000;
                insertCategory(stack, sustainedCategory, "hc-sustained-" + threads, sustainedStock);
                var diagnostics = stack.json.createObjectNode();
                String countSql = "SELECT COUNT(*) FROM (" + orderItemsQuery(sustainedCategory) + ") orders";
                JmeterRun jmeter;
                try (var probe = new CapacityProbe(stack, countSql, diagnostics)) {
                    jmeter = runJmeter(stack, reports, users, gateway, sustainedCategory, threads, sustainedSeconds);
                }
                // 原始等待 SQL 可能包含业务参数，报告仅保留聚合数据。
                diagnostics.remove("lockWaitQueries");
                long accepted = jmeter.okCount();
                Consistency consistency = awaitConsistency(stack, sustainedCategory, accepted, sustainedStock);
                Map<String, Object> sustained = new LinkedHashMap<>();
                sustained.put("stage", "jmeter-order-create-" + threads);
                sustained.put("threads", threads);
                sustained.put("diagnostics", diagnostics);
                sustained.put("durationSeconds", sustainedSeconds);
                sustained.put("accepted", accepted);
                sustained.put("sampleCount", jmeter.sampleCount());
                sustained.put("okCount", jmeter.okCount());
                sustained.put("koCount", jmeter.koCount());
                sustained.put("successRate", jmeter.successRate());
                sustained.put("successQps", jmeter.successQps());
                sustained.put("latencyMs", jmeter.latency());
                sustained.put("consistency", consistency.toMap());
                sustained.put("jmeterJtl", jmeter.jtl().toString());
                sustained.put("jmeterHtmlReport", jmeter.reportDirectory().toString());
                sustained.put("jmeterExitCode", jmeter.exitCode());
                sustainedReports.add(sustained);
                writeReport(stack, reports.resolve("sustained-jmeter-" + threads + ".json"), sustained);
                System.out.printf("HC jmeter threads=%d samples=%d ok=%d ko=%d successQps=%.2f p95=%.1fms%n",
                        threads, jmeter.sampleCount(), jmeter.okCount(), jmeter.koCount(),
                        jmeter.successQps(), jmeter.p95Millis());
            }
            summary.put("sustained", sustainedReports);
            writeReport(stack, reports.resolve("summary.json"), summary);
        }
    }

    private List<StockLevel> stockLevels(int maxBuyers) {
        String configured = System.getProperty("ticket.benchmark.hc.levels", "64:8,128:16,256:32,256:8");
        List<StockLevel> levels = new ArrayList<>();
        for (String item : configured.split(",")) {
            String[] parts = item.trim().split(":");
            int buyers = Integer.parseInt(parts[0].trim());
            int stock = Integer.parseInt(parts[1].trim());
            if (buyers <= maxBuyers) {
                levels.add(new StockLevel(buyers, stock));
            }
        }
        assertThat(levels).as("至少需要一个不超过程序买家池的争抢档位").isNotEmpty();
        return levels;
    }

    private void insertCategory(TicketStack stack, int categoryId, String name, int stock) throws SQLException {
        update(stack, """
                INSERT INTO ticket_program.d_ticket_category
                (id,program_id,show_time_id,name,price,total_stock,remain_stock)
                VALUES (%d,1001,3001,'%s',680,%d,%d)
                """.formatted(categoryId, name, stock, stock));
    }

    private BurstResult burst(TicketStack stack, List<CommerceIT.Buyer> buyers, int categoryId) throws Exception {
        List<AttemptOutcome> outcomes = Collections.synchronizedList(new ArrayList<>(buyers.size()));
        long started = System.nanoTime();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>(buyers.size());
            for (CommerceIT.Buyer buyer : buyers) {
                futures.add(executor.submit(() -> {
                    start.await();
                    long sent = System.nanoTime();
                    try {
                        TicketStack.HttpResult response = stack.post("gateway", ORDERS, buyer.token(), Map.of(
                                "programId", "1001", "showTimeId", "3001",
                                "categoryId", String.valueOf(categoryId), "quantity", 1,
                                "ticketUserIds", List.of(buyer.ticketUserId()),
                                "clientToken", UUID.randomUUID().toString(),
                                "seatMode", "NONE", "seatNos", List.of()));
                        int code = response.json().path("code").asInt(-1);
                        String orderNumber = code == 0
                                ? response.data().path("orderNumber").asText() : null;
                        outcomes.add(new AttemptOutcome(response.status(), code,
                                (System.nanoTime() - sent) / 1_000_000.0, orderNumber, null));
                    } catch (Exception e) {
                        outcomes.add(new AttemptOutcome(0, -1,
                                (System.nanoTime() - sent) / 1_000_000.0, null,
                                e.getClass().getSimpleName() + ": " + e.getMessage()));
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(120, TimeUnit.SECONDS);
            }
        }
        long elapsedNanos = System.nanoTime() - started;
        return new BurstResult(buyers.size(), elapsedNanos, List.copyOf(outcomes));
    }

    private Consistency awaitConsistency(TicketStack stack, int categoryId, long accepted, int stock)
            throws Exception {
        String items = orderItemsQuery(categoryId);
        String orderCheck = "SELECT CONCAT(COUNT(*),':',COUNT(DISTINCT order_number)) FROM (" + items + ") orders";
        String stockCheck = stockCheckQuery(categoryId);
        TicketStack.await("高并发订单与库存一致 category=" + categoryId, Duration.ofSeconds(120), () -> {
            try {
                long orders = Long.parseLong(scalar(stack, orderCheck).split(":")[0]);
                String[] stockValues = scalar(stack, stockCheck).split(":");
                long deducted = Long.parseLong(stockValues[0]);
                long released = Long.parseLong(stockValues[1]);
                return orders == accepted && deducted - released == accepted;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        });
        String orderCount = scalar(stack, orderCheck);
        String[] orderParts = orderCount.split(":");
        String stockCount = scalar(stack, stockCheck);
        String[] stockParts = stockCount.split(":");
        long orders = Long.parseLong(orderParts[0]);
        long distinctOrders = Long.parseLong(orderParts[1]);
        long deducted = Long.parseLong(stockParts[0]);
        long released = Long.parseLong(stockParts[1]);
        long remaining = Long.parseLong(stockParts[2]);
        assertThat(accepted).as("快照不能超卖 category=" + categoryId).isBetween(0L, (long) stock);
        assertThat(orders).as("订单数应等于受理成功数 category=" + categoryId).isEqualTo(accepted);
        assertThat(distinctOrders).as("同一订单号不能重复落库 category=" + categoryId).isEqualTo(orders);
        assertThat(deducted).as("库存扣减流水应等于受理成功数 category=" + categoryId).isEqualTo(accepted);
        assertThat(released).as("高并发下单完成后 RELEASE 流水应为 0").isZero();
        assertThat(remaining).as("库存余量应与受理成功数互补 category=" + categoryId).
                isEqualTo(stock - accepted);
        return new Consistency(orders, distinctOrders, deducted, released, remaining,
                accepted > stock ? accepted - stock : 0);
    }

    private String orderItemsQuery(int categoryId) {
        return IntStream.range(0, 8).mapToObj(shard -> """
                SELECT order_number FROM ticket_order_%d.d_order_item_%d WHERE category_id=%d
                """.formatted(shard / 4, shard % 4, categoryId)).collect(Collectors.joining(" UNION ALL "));
    }

    private String stockCheckQuery(int categoryId) {
        return """
                SELECT CONCAT(SUM(type=1),':',COALESCE(SUM(type=2),0),':',
                    (SELECT remain_stock FROM ticket_program.d_ticket_category WHERE id=%d))
                FROM ticket_program.d_stock_log WHERE category_id=%d
                """.formatted(categoryId, categoryId);
    }

    private JmeterRun runJmeter(TicketStack stack, Path reports, Path users, URI gateway, int categoryId,
                                int threads, int seconds) throws Exception {
        Path jmeter = Path.of(System.getProperty("ticket.benchmark.jmeter",
                "E:/jmeter/apache-jmeter-5.6.3/bin/jmeter.bat"));
        assertThat(Files.exists(jmeter)).as("JMeter 不存在：%s（可用 -Dticket.benchmark.jmeter=... 指定）", jmeter).isTrue();
        String reportDirName = "jmeter-report-" + threads;
        Path reportDirectory = reports.resolve(reportDirName);
        deleteRecursively(reportDirectory);
        Path jtl = reports.resolve("jmeter-order-create-" + threads + ".jtl");
        Files.deleteIfExists(jtl);
        Path log = reports.resolve("jmeter-order-create-" + threads + ".log");
        List<String> command = new ArrayList<>(List.of(
                "cmd.exe", "/c", jmeter.toString(), "-n",
                "-t", TicketStack.ROOT.resolve("tools/jmeter/order-create.jmx").toString(),
                "-l", jtl.toString(), "-j", log.toString(),
                "-e", "-o", reportDirectory.toString(),
                "-Jhost=" + gateway.getHost(),
                "-Jport=" + gateway.getPort(),
                "-Jthreads=" + threads,
                "-Jrampup=0",
                "-Jduration=" + seconds,
                "-JusersFile=" + users.toAbsolutePath().toString().replace('\\', '/'),
                "-JprogramId=1001",
                "-JcategoryId=" + categoryId,
                "-JshowTimeId=3001"));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).
                redirectOutput(reports.resolve("jmeter-" + threads + ".out.log").toFile());
        builder.environment().put("HEAP", "-Xms1g -Xmx2g");
        Process jmeterProcess = builder.start();
        int exitCode;
        try {
            boolean finished = jmeterProcess.waitFor(seconds + 120L, TimeUnit.SECONDS);
            if (!finished) {
                jmeterProcess.destroyForcibly();
                throw new AssertionError("JMeter 压测超时 threads=" + threads);
            }
            exitCode = jmeterProcess.exitValue();
        } finally {
            if (jmeterProcess.isAlive()) {
                jmeterProcess.destroyForcibly();
            }
        }
        Path statistics = reportDirectory.resolve("statistics.json");
        assertThat(Files.exists(statistics)).as("JMeter 未生成 statistics.json（exit=%s）", exitCode).isTrue();
        JsonNode root = stack.json.readTree(statistics.toFile());
        JsonNode total = root.path("Total");
        if (!total.isObject()) {
            var fields = root.fields();
            assertThat(fields.hasNext()).isTrue();
            total = fields.next().getValue();
        }
        long sampleCount = total.path("sampleCount").asLong();
        long koCount = total.path("errorCount").asLong();
        long okCount = sampleCount - koCount;
        double successRate = sampleCount == 0 ? 0 : okCount / (double) sampleCount;
        double successQps = total.path("throughput").asDouble() * successRate;
        double p95 = total.path("pct2ResTime").asDouble();
        Map<String, Object> latency = new LinkedHashMap<>();
        latency.put("avg", total.path("meanResTime").asDouble());
        latency.put("p50", total.path("medianResTime").asDouble());
        latency.put("p95", p95);
        latency.put("p99", total.path("pct3ResTime").asDouble());
        latency.put("max", total.path("maxResTime").asDouble());
        return new JmeterRun(sampleCount, okCount, koCount, successRate, successQps, latency, p95,
                jtl, reportDirectory, exitCode);
    }

    private void deleteRecursively(Path path) throws Exception {
        if (!Files.exists(path)) {
            return;
        }
        try (var stream = Files.walk(path)) {
            for (Path child : stream.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(child);
            }
        }
    }

    private Map<String, Object> burstReport(String stage, StockLevel level, int repeat,
                                            BurstResult result, Consistency consistency) {
        List<Double> allLatencies = result.outcomes().stream().
                map(AttemptOutcome::latencyMillis).sorted().toList();
        List<Double> successLatencies = result.outcomes().stream().
                filter(outcome -> outcome.code() == 0).
                map(AttemptOutcome::latencyMillis).sorted().toList();
        Map<String, Long> codeCounts = new LinkedHashMap<>();
        Map<String, Long> statusCounts = new LinkedHashMap<>();
        for (AttemptOutcome outcome : result.outcomes()) {
            String codeKey = outcome.code() == -1 ? "EXCEPTION" : String.valueOf(outcome.code());
            codeCounts.merge(codeKey, 1L, Long::sum);
            statusCounts.merge(String.valueOf(outcome.status()), 1L, Long::sum);
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("stage", stage);
        row.put("buyers", level.buyers());
        row.put("stock", level.stock());
        row.put("repeat", repeat);
        row.put("attempts", result.total());
        row.put("accepted", result.accepted());
        row.put("stockExhausted", result.stockExhausted());
        row.put("otherFailures", result.otherFailures());
        row.put("elapsedMillis", round(result.elapsedMillis()));
        row.put("acceptedQps", round(result.accepted() * 1000.0 / Math.max(1.0, result.elapsedMillis())));
        row.put("allLatencyMs", percentiles(allLatencies));
        row.put("successLatencyMs", percentiles(successLatencies));
        row.put("businessCodeCounts", codeCounts);
        row.put("httpStatusCounts", statusCounts);
        row.put("errorSamples", result.outcomes().stream().
                filter(outcome -> outcome.error() != null).
                limit(5).map(AttemptOutcome::error).toList());
        row.put("consistency", consistency.toMap());
        return row;
    }

    private Map<String, Object> percentiles(List<Double> sorted) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("min", sorted.isEmpty() ? 0.0 : round(sorted.getFirst()));
        result.put("p50", round(percentile(sorted, 0.50)));
        result.put("p95", round(percentile(sorted, 0.95)));
        result.put("p99", round(percentile(sorted, 0.99)));
        result.put("max", sorted.isEmpty() ? 0.0 : round(sorted.getLast()));
        result.put("avg", sorted.isEmpty() ? 0.0 : round(sorted.stream().mapToDouble(Double::doubleValue).average().orElse(0)));
        return result;
    }

    private double percentile(List<Double> sorted, double quantile) {
        if (sorted.isEmpty()) {
            return 0D;
        }
        int index = Math.max(0, Math.min(sorted.size() - 1,
                (int) Math.ceil(sorted.size() * quantile) - 1));
        return sorted.get(index);
    }

    private double round(double value) {
        return Math.round(value * 100D) / 100D;
    }

    private Path reportsDirectory() throws Exception {
        String label = System.getProperty("ticket.benchmark.label", "local");
        assertThat(label).matches("[a-zA-Z0-9_-]+");
        return Files.createDirectories(Path.of("target", "capacity", label, "high-concurrency")).
                toAbsolutePath().normalize();
    }

    private void writeReport(TicketStack stack, Path path, Object report) throws Exception {
        stack.json.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), report);
    }

    private record StockLevel(int buyers, int stock) {
    }

    private record AttemptOutcome(int status, int code, double latencyMillis, String orderNumber, String error) {
    }

    private record BurstResult(int total, long elapsedNanos, List<AttemptOutcome> outcomes) {

        long accepted() {
            return outcomes.stream().filter(outcome -> outcome.code() == 0).count();
        }

        long stockExhausted() {
            return outcomes.stream().filter(outcome -> outcome.code() == 40903).count();
        }

        long otherFailures() {
            return outcomes.stream().filter(outcome -> outcome.code() != 0 && outcome.code() != 40903).count();
        }

        double elapsedMillis() {
            return elapsedNanos / 1_000_000.0;
        }

        double allP95Millis() {
            return percentileOf(outcomes.stream().map(AttemptOutcome::latencyMillis).sorted().toList(), 0.95);
        }

        double allP99Millis() {
            return percentileOf(outcomes.stream().map(AttemptOutcome::latencyMillis).sorted().toList(), 0.99);
        }

        private static double percentileOf(List<Double> sorted, double quantile) {
            if (sorted.isEmpty()) {
                return 0D;
            }
            int index = Math.max(0, Math.min(sorted.size() - 1,
                    (int) Math.ceil(sorted.size() * quantile) - 1));
            return sorted.get(index);
        }
    }

    private record Consistency(long orders, long distinctOrders, long deducted, long released,
                               long remaining, long oversold) {

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("orders", orders);
            map.put("distinctOrders", distinctOrders);
            map.put("deducted", deducted);
            map.put("released", released);
            map.put("remaining", remaining);
            map.put("oversold", oversold);
            return map;
        }
    }

    private record JmeterRun(long sampleCount, long okCount, long koCount, double successRate,
                             double successQps, Map<String, Object> latency, double p95Millis,
                             Path jtl, Path reportDirectory, int exitCode) {
    }
}
