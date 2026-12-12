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
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.ticket.integration.CommerceIT.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 容量压测集成测试（默认不执行，需 -Dticket.benchmark=true）：
 * 对比“单账号连续下单”与“独立买家并发下单”的吞吐，并核对订单与库存流水的一致性。
 */
@EnabledIfSystemProperty(named = "ticket.benchmark", matches = "true")
class CapacityIT {
    private static final int STOCK = 100_000;

    @TempDir(cleanup = CleanupMode.ON_SUCCESS)
    Path work;

    @Test
    @DisplayName("单账号下单与独立买家并发的吞吐对比与库存一致性校验")
    void comparesSingleAccountWithIndependentBuyers() throws Exception {
        Path reports = Files.createDirectories(Path.of("target", "capacity"));
        try (TicketStack stack = new TicketStack(work)) {
            stack.start(true);
            update(stack, "UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001");
            List<Buyer> buyers = new ArrayList<>();
            for (int index = 0; index < 32; index++) {
                buyers.add(register(stack, index));
            }
            Path pool = work.resolve("buyers-capacity.csv");
            Files.write(pool, buyers.stream().map(buyer -> buyer.token() + "," + buyer.ticketUserId()).toList());
            try {
                run(stack, reports, "warmup", 4100, 8, 15, List.of("--users-file", pool.toString()));
                Buyer buyer = buyers.getFirst();
                run(stack, reports, "single-16", 4101, 16, 12,
                        List.of("--token", buyer.token(), "--ticket-user-ids", buyer.ticketUserId()));
                for (int concurrency : List.of(4, 8, 16, 32)) {
                    run(stack, reports, "multi-" + concurrency, 4200 + concurrency, concurrency, 12,
                            List.of("--users-file", pool.toString()));
                }
            } finally {
                Files.deleteIfExists(pool);
            }
        }
    }

    private void run(TicketStack stack, Path reports, String stage, int category, int concurrency,
                     int seconds, List<String> auth) throws Exception {
        update(stack, """
                INSERT INTO ticket_program.d_ticket_category
                (id,program_id,show_time_id,name,price,total_stock,remain_stock)
                VALUES (%d,1001,3001,'%s',680,%d,%d)
                """.formatted(category, stage, STOCK, STOCK));
        Path report = reports.resolve(stage + ".json");
        var command = new ArrayList<>(List.of(TicketStack.javaExecutable(),
                TicketStack.ROOT.resolve("tools/loadtest/LoadTest.java").toString(), "--scenario", "order-create",
                "--base-url", stack.url("gateway"), "--program-id", "1001", "--show-time-id", "3001",
                "--category-id", String.valueOf(category), "--concurrency", String.valueOf(concurrency),
                "--duration-seconds", String.valueOf(seconds), "--timeout-ms", "6000", "--settlement-timeout-ms", "15000",
                "--output-json", report.toString()));
        command.addAll(auth);
        Process load = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(reports.resolve(stage + ".log").toFile()).start();
        try {
            assertThat(load.waitFor(80, TimeUnit.SECONDS)).as("压测超时 %s", stage).isTrue();
            assertThat(load.exitValue()).as("压测启动失败 %s，日志见 %s", stage, reports).isLessThanOrEqualTo(1);
        } finally {
            load.destroyForcibly();
        }
        var result = stack.json.readTree(report.toFile()).path("result");
        long accepted = result.path("success").asLong();
        assertThat(accepted).as(result.toString()).isPositive();
        String items = IntStream.range(0, 8).mapToObj(shard -> """
                SELECT order_number FROM ticket_order_%d.d_order_item_%d WHERE category_id=%d
                """.formatted(shard / 4, shard % 4, category)).collect(Collectors.joining(" UNION ALL "));
        String orderCheck = "SELECT CONCAT(COUNT(*),':',COUNT(DISTINCT order_number)) FROM (" + items + ") orders";
        String stockCheck = """
                SELECT CONCAT(SUM(type=1),':',COALESCE(SUM(type=2),0),':',
                    (SELECT remain_stock FROM ticket_program.d_ticket_category WHERE id=%d))
                FROM ticket_program.d_stock_log WHERE category_id=%d
                """.formatted(category, category);
        TicketStack.await("压测落库 " + stage, Duration.ofSeconds(30),
                () -> readCount(stack, orderCheck) >= accepted);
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
        var confirmation = stack.json.createObjectNode()
                .put("orders", orders).put("deducted", deducted).put("released", released)
                .put("remaining", Long.parseLong(values[2]))
                .put("settledQps", orders * 1_000.0 / result.path("elapsedMillis").asLong());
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
