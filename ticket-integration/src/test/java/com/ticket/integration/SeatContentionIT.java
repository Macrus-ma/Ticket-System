package com.ticket.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.ticket.integration.CommerceIT.*;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "ticket.benchmark.seat", matches = "[ABCD](,[ABCD])*")
class SeatContentionIT {
    @TempDir
    Path work;

    @Test
    void race() throws Exception {
        Path reports = Files.createDirectories(Path.of("target", "seat", System.getProperty("ticket.benchmark.label", "run")));
        List<String> quotas = List.of("--ticket.ticket.quota.max-per-account=100000",
                "--ticket.ticket.quota.max-per-id=100000");
        try (TicketStack stack = new TicketStack(work)) {
            stack.start(true, false, Map.of("trade", quotas));
            update(stack, "UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001");
            update(stack, "UPDATE ticket_order_0.d_risk_rule SET enabled=0");
            List<Buyer> buyers = new ArrayList<>();
            try (var pool = Executors.newFixedThreadPool(6)) {
                var jobs = IntStream.range(0, 500).mapToObj(n -> pool.submit(() -> register(stack, n))).toList();
                for (var job : jobs) {
                    buyers.add(job.get());
                }
            }
            assertThat(buyers).extracting(Buyer::ticketUserId).doesNotHaveDuplicates();
            int category = 61000;
            List<String> failures = new ArrayList<>();
            for (String variant : System.getProperty("ticket.benchmark.seat").split(",")) {
                String build = variant.equals("D") ? "C" : variant;
                var args = new ArrayList<>(quotas);
                args.add("--ticket.sharding.maximum-pool-size=" + (variant.equals("D") ? 20 : 10));
                stack.restartTrade(TicketStack.ROOT.resolve(".check/seat/" + build + "/ticket-trade-service-1.0.0.jar"), args);
                run(stack, buyers.subList(0, 5), category++, 5, null);
                for (int n : List.of(20, 500)) {
                    Path file = reports.resolve(category + "-" + variant + "-" + n + ".json");
                    try {
                        run(stack, buyers.subList(0, n), category++, n == 500 ? 50 : n, file);
                    } catch (AssertionError failure) {
                        failures.add(file + ": " + failure.getMessage());
                    }
                }
            }
            assertThat(failures).isEmpty();
        }
    }

    private void run(TicketStack stack, List<Buyer> buyers, int category, int stock, Path file) throws Exception {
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
        report.put("orders", confirmed.size());
        report.put("seats", seats.size());
        report.put("matched", confirmed.stream().sorted().toList().equals(expected));
        report.put("deducted:released:remaining", inventory);
        if (file != null) {
            stack.json.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), report);
            System.out.println(file + " " + report);
        }
        assertThat(confirmed).hasSize(stock).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(seats).hasSize(stock).doesNotContainNull();
        assertThat(inventory).isEqualTo(stock + ":0:0");
    }

    private String union(String table, String fields, String filter) {
        return IntStream.range(0, 8).mapToObj(s ->
                "SELECT %s FROM ticket_order_%d.d_order_%s_%d%s".formatted(fields, s / 4, table, s % 4, filter)).
                collect(Collectors.joining(" UNION ALL "));
    }

    private List<Double> times(List<Outcome> results) {
        var times = results.stream().map(Outcome::ms).sorted().toList();
        if (times.isEmpty()) {
            return List.of();
        }
        return List.of(50, 95, 99).stream().map(p -> times.get((p * times.size() - 1) / 100)).toList();
    }

    private Outcome order(TicketStack stack, Buyer buyer, String body, String seat) throws InterruptedException {
        long begin = System.nanoTime();
        String first = null;
        String number = null;
        String status;
        while (true) {
            boolean retry;
            try {
                var response = stack.send(stack.request("gateway", "/api/order/orders", buyer.token()).
                        timeout(Duration.ofSeconds(30)).header("Content-Type", "application/json").
                        POST(HttpRequest.BodyPublishers.ofString(body)));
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
        return new Outcome(first == null ? status : first, status, number, seat, (System.nanoTime() - begin) / 1e6);
    }

    private record Outcome(String initial, String status, String number, String seat, double ms) {
    }
}
