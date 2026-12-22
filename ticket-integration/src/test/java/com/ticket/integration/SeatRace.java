package com.ticket.integration;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.ticket.integration.CommerceIT.*;
import static org.assertj.core.api.Assertions.assertThat;

final class SeatRace {
    static void run(TicketStack stack, List<Buyer> buyers, int category, int stock, Path file) throws Exception {
        update(stack, """
                INSERT INTO ticket_program.d_ticket_category
                (id,program_id,show_time_id,name,price,total_stock,remain_stock)
                VALUES (%d,1001,3001,'seat-%d',680,%d,%d)
                """.formatted(category, category, stock, stock));
        update(stack, "INSERT INTO ticket_program.d_seat (id,program_id,category_id,show_time_id,seat_no,row_no,col_no,area,price) VALUES " +
                IntStream.range(0, stock).mapToObj(i -> "(%d,1001,%d,3001,'H%d-%02d',%d,%d,'Test',680)".
                        formatted(category * 100 + i, category, category, i + 1, i / 10 + 1, i % 10 + 1)).collect(Collectors.joining(",")));
        var report = new LinkedHashMap<String, Object>();
        var ready = new CountDownLatch(buyers.size());
        var start = new CountDownLatch(1);
        List<Outcome> results = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Outcome>> jobs = new ArrayList<>();
            for (Buyer buyer : buyers) {
                String seat = "H%d-%02d".formatted(category, jobs.size() % stock + 1);
                String body = stack.json.writeValueAsString(Map.of(
                        "programId", "1001", "showTimeId", "3001", "categoryId", String.valueOf(category),
                        "quantity", 1, "ticketUserIds", List.of(buyer.ticketUserId()), "clientToken", UUID.randomUUID().toString(),
                        "seatMode", "SPECIFIC", "seatNos", List.of(seat)));
                jobs.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return order(stack, buyer, body, seat);
                }));
            }
            ready.await();
            if (TicketStack.TRACE_SEATS && file != null) {
                SeatDiagnostics.resetStatistics(stack);
            }
            try (var probe = new SeatProbe(stack, report)) {
                start.countDown();
                for (var job : jobs) {
                    results.add(job.get());
                }
            }
        }
        var success = results.stream().filter(r -> r.number != null).toList();
        report.put("initial", results.stream().collect(Collectors.groupingBy(Outcome::initial, Collectors.counting())));
        report.put("final", results.stream().collect(Collectors.groupingBy(Outcome::status, Collectors.counting())));
        report.put("allMs", times(results));
        report.put("successMs", times(success));
        if (TicketStack.TRACE_SEATS && file != null) {
            report.put("sql", SeatDiagnostics.statements(stack));
            report.put("categoryLockWindowsMs", SeatDiagnostics.categoryLockWindows(stack));
            report.put("orderSql", SeatDiagnostics.orderSql(stack));
            report.put("historyRows", scalar(stack,
                    "SELECT COUNT(*) FROM performance_schema.events_statements_history_long"));
            report.put("historyCapacity", scalar(stack,
                    "SELECT @@performance_schema_events_statements_history_long_size"));
            report.put("requestTables", SeatDiagnostics.physicalCounts(stack, category, true));
            report.put("orderTables", SeatDiagnostics.physicalCounts(stack, category, false));
            report.put("userBuckets", scalar(stack, """
                    SELECT GROUP_CONCAT(CONCAT(bucket, ':', n) ORDER BY bucket)
                    FROM (SELECT MOD(user_id,8) bucket, COUNT(DISTINCT user_id) n
                          FROM ticket_user.d_ticket_user GROUP BY MOD(user_id,8)) by_bucket
                    """));
        }
        Thread.sleep(1500);
        String items = union("item", "order_number", " WHERE category_id=" + category);
        String snapshots = union("ticket_user", "order_number,seat_no", "");
        String orders = IntStream.range(0, 8).mapToObj(s ->
                "SELECT order_number,status FROM ticket_order_%d.d_order_%d".formatted(s / 4, s % 4)).
                collect(Collectors.joining(" UNION ALL "));
        String sql = "SELECT i.order_number,t.seat_no,s.seat_no,o.status FROM (" + items + ") i LEFT JOIN (" +
                snapshots + ") t ON t.order_number=i.order_number LEFT JOIN ticket_program.d_seat s ON " +
                "s.order_number=i.order_number AND s.category_id=" + category + " LEFT JOIN (" + orders + ") o ON o.order_number=i.order_number";
        List<String> confirmed = new ArrayList<>();
        Set<String> seats = new HashSet<>();
        try (var connection = stack.database(); var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                confirmed.add(rows.getString(1) + "/" + rows.getString(2) + "/" + rows.getString(3) + "/" + rows.getString(4));
                seats.add(rows.getString(3));
            }
        }
        String inventory = scalar(stack, """
                SELECT CONCAT(SUM(type=1),':',COALESCE(SUM(type=2),0),':',
                    (SELECT remain_stock FROM ticket_program.d_ticket_category WHERE id=%d))
                FROM ticket_program.d_stock_log WHERE category_id=%d
                """.formatted(category, category));
        var expected = success.stream().map(r -> r.number + "/" + r.seat + "/" + r.seat + "/1").sorted().toList();
        String logMatches = scalar(stack, """
                SELECT COUNT(DISTINCT l.order_number)
                FROM ticket_program.d_stock_log l JOIN ticket_program.d_seat s
                  ON s.order_number=l.order_number AND s.category_id=l.category_id AND s.seat_no=l.seat_info
                WHERE l.category_id=%d AND l.quantity=1 AND l.type=1
                """.formatted(category));
        report.put("matchedDeductions", Integer.parseInt(logMatches));
        report.put("orders", confirmed.size());
        report.put("seats", seats.size());
        report.put("matched", confirmed.stream().sorted().toList().equals(expected));
        report.put("deducted:released:remaining", inventory);
        if (file != null) {
            stack.json.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), report);
            if (TicketStack.TRACE_SEATS) {
                SeatDiagnostics.export(stack, file, results);
            }
            System.out.println(file + " " + report.get("allMs"));
        }
        assertThat(confirmed).hasSize(stock).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(seats).hasSize(stock).doesNotContainNull();
        assertThat(inventory).isEqualTo(stock + ":0:0");
        assertThat(logMatches).isEqualTo(Integer.toString(stock));
    }

    private static String union(String table, String fields, String filter) {
        return IntStream.range(0, 8).mapToObj(s ->
                "SELECT %s FROM ticket_order_%d.d_order_%s_%d%s".formatted(fields, s / 4, table, s % 4, filter)).
                collect(Collectors.joining(" UNION ALL "));
    }

    private static List<Double> times(List<Outcome> results) {
        var times = results.stream().map(Outcome::ms).sorted().toList();
        if (times.isEmpty()) {
            return List.of();
        }
        return List.of(50, 95, 99).stream().map(p -> times.get((p * times.size() - 1) / 100)).toList();
    }

    private static Outcome order(TicketStack stack, Buyer buyer, String body, String seat) throws InterruptedException {
        long begin = System.nanoTime();
        String traceId = "";
        String first = null;
        String number = null;
        String status;
        while (true) {
            boolean retry;
            try {
                var response = stack.send(stack.request("gateway", "/api/order/orders", buyer.token()).
                        timeout(Duration.ofSeconds(30)).header("Content-Type", "application/json").
                        POST(HttpRequest.BodyPublishers.ofString(body)));
                traceId = response.traceId();
                int code = response.json().path("code").asInt(-1);
                var data = response.json().path("data");
                if (response.status() == 200 && code == 0) {
                    if (data.hasNonNull("failureCode")) {
                        code = data.get("failureCode").asInt();
                    } else if (data.path("pending").asBoolean()) {
                        code = -2;
                    } else {
                        number = data.path("orderNumber").asText(null);
                    }
                }
                status = response.status() + "/" + code;
                retry = Set.of(408, 502, 504).contains(response.status());
            } catch (IOException e) {
                status = e.getClass().getSimpleName();
                retry = true;
            }
            if (!retry || first != null) {
                break;
            }
            first = status;
            Thread.sleep(ThreadLocalRandom.current().nextInt(500, 1501));
        }
        return new Outcome(first == null ? status : first, status, number, seat, traceId, (System.nanoTime() - begin) / 1e6);
    }

    record Outcome(String initial, String status, String number, String seat, String traceId, double ms) {
    }
}
