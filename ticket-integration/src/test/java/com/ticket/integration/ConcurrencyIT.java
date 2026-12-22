package com.ticket.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpRequest;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.ticket.integration.CommerceIT.awaitRow;
import static com.ticket.integration.CommerceIT.register;
import static com.ticket.integration.CommerceIT.scalar;
import static com.ticket.integration.CommerceIT.update;
import static org.assertj.core.api.Assertions.assertThat;

class ConcurrencyIT {
    private static final String PROGRAMS = "/api/program/programs";
    private static final String ORDERS = "/api/order/orders";

    @TempDir(cleanup = CleanupMode.ON_SUCCESS)
    Path work;

    @Test
    void preservesInventoryAndSeparatesRateLimitBudgets() throws Exception {
        try (var stack = new TicketStack(work)) {
            stack.start(true, true, Map.of(
                    "gateway", List.of("--GATEWAY_RATE_LIMIT_PROGRAM=2",
                            "--GATEWAY_RATE_LIMIT_ORDER_STATUS=2", "--GATEWAY_RATE_LIMIT_AUTH=60"),
                    "program", List.of("--ticket.program.stock.conditional-deduct-enabled=true")));
            var buyers = new ArrayList<CommerceIT.Buyer>();
            for (int index = 0; index < 8; index++) {
                buyers.add(register(stack, index, "TEST0" + index));
            }
            checkRateLimitBudgets(stack, buyers.get(0), buyers.get(1));
            seedStock(stack);
            checkOrderValidation(stack, buyers.getFirst());
            checkStockContention(stack, buyers);
            checkSeatContention(stack, buyers.subList(0, 2));
            checkPartialSeatConflict(stack, buyers.getLast());
            checkDependencyFailureAndRetry(stack);
        }
    }

    private void checkOrderValidation(TicketStack stack, CommerceIT.Buyer buyer) throws Exception {
        var invalid = stack.post("gateway", ORDERS, buyer.token(), Map.of(
                "programId", "1001", "showTimeId", "3001", "categoryId", "9101", "quantity", 1,
                "ticketUserIds", Collections.singletonList(null), "clientToken", UUID.randomUUID().toString()));
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.json().path("message").asText()).contains("购票人 ID 不能为空");
        for (String mode : List.of("NONE", "AUTO")) {
            var conflicting = new Attempt(buyer, 9101, mode, List.of("A-01"), UUID.randomUUID().toString());
            assertThat(conflicting.send(stack).json().path("code").asInt()).isEqualTo(40000);
        }
    }

    private void checkRateLimitBudgets(TicketStack stack, CommerceIT.Buyer first, CommerceIT.Buyer second)
            throws Exception {
        stack.get("gateway", PROGRAMS, null).data();
        stack.get("gateway", PROGRAMS, "invalid-token").data();
        assertThat(stack.send(stack.request("gateway", PROGRAMS, null).header("X-User-Id", "123").GET()).status()).
                isEqualTo(429);
        for (int index = 0; index < 2; index++) {
            stack.get("gateway", PROGRAMS, first.token()).data();
        }
        assertThat(stack.get("gateway", PROGRAMS, first.token()).status()).isEqualTo(429);
        stack.get("gateway", PROGRAMS, second.token()).data();

        var credentials = Map.of("account", "cookie-capacity@example.test", "password", "CookieTest123");
        stack.post("gateway", "/api/user/auth/register", null,
                Map.of("email", credentials.get("account"), "password", credentials.get("password"))).data();
        String cookie = stack.sendRaw(stack.request("gateway", "/api/user/auth/browser-login", null).
                header("Origin", "http://localhost:5173").
                header("Content-Type", "application/json").
                POST(HttpRequest.BodyPublishers.ofString(stack.json.writeValueAsString(credentials)))).
                headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        var cookieRead = stack.request("gateway", PROGRAMS, null).header("Cookie", cookie).GET();
        assertThat(stack.send(cookieRead).status()).isEqualTo(200);
        var logout = stack.request("gateway", "/api/user/auth/logout", null).
                header("Cookie", cookie).header("Origin", "http://localhost:5173").
                POST(HttpRequest.BodyPublishers.noBody());
        stack.send(logout).data();
        assertThat(stack.send(cookieRead).status()).isEqualTo(429);

        String status = ORDERS + "/10000000000000000000/status";
        for (int index = 0; index < 2; index++) {
            var response = stack.sendRaw(stack.request("gateway", status, first.token()).GET());
            assertThat(response.statusCode()).isNotEqualTo(429);
            assertThat(response.headers().firstValue("X-RateLimit-Limit")).hasValue("2");
        }
        assertThat(stack.get("gateway", status, first.token()).status()).isEqualTo(429);
        var orderList = stack.sendRaw(stack.request("gateway", ORDERS, first.token()).GET());
        assertThat(orderList.statusCode()).isEqualTo(200);
        assertThat(orderList.headers().firstValue("X-RateLimit-Remaining")).hasValue("59");
    }

    private void seedStock(TicketStack stack) throws Exception {
        update(stack, "UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001");
        update(stack, """
                INSERT INTO ticket_program.d_program_show_time (id,program_id,show_time)
                VALUES (3991,1001,DATE_ADD(NOW(), INTERVAL 15 DAY))
                """);
        update(stack, """
                INSERT INTO ticket_program.d_ticket_category (id,program_id,show_time_id,name,price,total_stock,remain_stock)
                VALUES (9101,1001,3001,'同票档',680,3,3),
                       (9102,1001,3001,'指定座',680,2,2),
                       (9103,1001,3991,'其他场次',680,1,1)
                """);
        update(stack, """
                INSERT INTO ticket_program.d_seat (id,program_id,category_id,show_time_id,seat_no,row_no,col_no,area,price)
                VALUES (910201,1001,9102,3001,'A-01',1,1,'Test',680)
                """);
    }

    private void checkPartialSeatConflict(TicketStack stack, CommerceIT.Buyer buyer) throws Exception {
        update(stack, """
                INSERT INTO ticket_program.d_ticket_category
                    (id,program_id,show_time_id,name,price,total_stock,remain_stock)
                VALUES (9104,1001,3001,'多座回滚',680,3,2)
                """);
        update(stack, """
                INSERT INTO ticket_program.d_seat
                    (id,program_id,category_id,show_time_id,seat_no,row_no,col_no,area,price,sell_status,order_number)
                VALUES (910401,1001,9104,3001,'C-01',1,1,'Test',680,0,NULL),
                       (910402,1001,9104,3001,'C-02',1,2,'Test',680,2,'previous'),
                       (910403,1001,9104,3001,'C-03',1,3,'Test',680,0,NULL)
                """);
        String second = stack.post("gateway", "/api/user/ticket-users", buyer.token(), Map.of(
                "name", "Second", "idType", 2, "idNumber", "EX91040002")).data().path("id").asText();
        var failed = stack.post("gateway", ORDERS, buyer.token(), Map.of(
                "programId", "1001", "showTimeId", "3001", "categoryId", "9104", "quantity", 2,
                "ticketUserIds", List.of(buyer.ticketUserId(), second), "clientToken", UUID.randomUUID().toString(),
                "seatMode", "SPECIFIC", "seatNos", List.of("C-01", "C-02")));
        assertThat(failed.json().path("code").asInt()).isEqualTo(40900);
        assertThat(scalar(stack, "SELECT remain_stock FROM ticket_program.d_ticket_category WHERE id=9104")).
                isEqualTo("2");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_program.d_seat WHERE id=910401 " +
                "AND sell_status=0 AND order_number IS NULL AND version=0")).isEqualTo("1");
        assertThat(scalar(stack, "SELECT order_number FROM ticket_program.d_seat WHERE id=910402 AND sell_status=2")).
                isEqualTo("previous");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_program.d_stock_log WHERE category_id=9104")).
                isEqualTo("0");
    }

    private void checkStockContention(TicketStack stack, List<CommerceIT.Buyer> buyers) throws Exception {
        var categories = stack.get("gateway", PROGRAMS + "/1001/categories?showTimeId=3991", buyers.get(1).token()).data();
        assertThat(categories.size()).isEqualTo(1);
        assertThat(categories.get(0).path("id").asText()).isEqualTo("9103");
        var attempt = new Attempt(buyers.getFirst(), 9103, "NONE", List.of(), UUID.randomUUID().toString());
        assertThat(attempt.send(stack).json().path("code").asInt()).isEqualTo(40000);
        update(stack, "UPDATE ticket_program.d_ticket_category SET status=0 WHERE id=9101");
        var closed = new Attempt(buyers.getFirst(), 9101, "NONE", List.of(), UUID.randomUUID().toString());
        assertThat(closed.send(stack).json().path("code").asInt()).isEqualTo(40904);
        update(stack, "UPDATE ticket_program.d_ticket_category SET status=1 WHERE id=9101");
        var attempts = buyers.stream().map(buyer -> new Attempt(buyer, 9101, "NONE", List.of(), UUID.randomUUID().toString())).toList();
        var results = race(stack, attempts);
        assertThat(results.stream().map(result -> result.json().path("code").asInt()).toList()).
                containsExactlyInAnyOrder(0, 0, 0, 40903, 40903, 40903, 40903, 40903);
        assertThat(scalar(stack, """
                SELECT GROUP_CONCAT(remain_after ORDER BY remain_after)
                FROM ticket_program.d_stock_log WHERE category_id=9101 AND type=1
                """)).isEqualTo("0,1,2");

        int firstWinner = -1;
        for (int index = 0; index < results.size(); index++) {
            if (results.get(index).json().path("code").asInt() == 0) {
                awaitOrder(stack, results.get(index).data().path("orderNumber").asText());
                if (firstWinner < 0) {
                    firstWinner = index;
                }
            }
        }
        String order = results.get(firstWinner).data().path("orderNumber").asText();
        var winner = attempts.get(firstWinner);
        assertThat(winner.send(stack).data().path("orderNumber").asText()).isEqualTo(order);
        var detail = stack.get("gateway", ORDERS + "/" + order, winner.buyer().token()).data();
        assertThat(detail.path("tickets").get(0).path("seatInfo").asText()).isEqualTo("未指定座位");
        var different = new Attempt(winner.buyer(), 9102, "AUTO", List.of(), winner.token());
        assertThat(different.send(stack).json().path("code").asInt()).isEqualTo(40900);
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_program.d_stock_log WHERE order_number='" + order
                + "' AND type=1")).isEqualTo("1");
        stack.post("gateway", ORDERS + "/" + order + "/cancel", winner.buyer().token(), Map.of()).data();
        awaitRow(stack, "1", "SELECT remain_stock FROM ticket_program.d_ticket_category WHERE id=9101");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_program.d_stock_log WHERE order_number='" + order
                + "' AND type=2")).isEqualTo("1");
    }

    private void checkSeatContention(TicketStack stack, List<CommerceIT.Buyer> buyers) throws Exception {
        var attempts = buyers.stream().map(buyer ->
                new Attempt(buyer, 9102, "SPECIFIC", List.of("A-01"), UUID.randomUUID().toString())).toList();
        var results = race(stack, attempts);
        var successes = results.stream().filter(result -> result.json().path("code").asInt(-1) == 0).toList();
        assertThat(successes).hasSize(1);
        String order = successes.getFirst().data().path("orderNumber").asText();
        awaitOrder(stack, order);
        int winner = results.indexOf(successes.getFirst());
        verifyRefundOwnership(stack, order, buyers.get(winner), buyers.get(1 - winner));
        String snapshotTable = orderTable(order, "d_order_ticket_user");
        assertThat(scalar(stack, "SELECT id_number FROM " + snapshotTable + " WHERE order_number='" + order + "'")).
                isEqualTo("******");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_program.d_stock_log WHERE category_id=9102 AND type=1")).
                isEqualTo("1");
        assertThat(scalar(stack, "SELECT remain_stock FROM ticket_program.d_ticket_category WHERE id=9102")).isEqualTo("1");
        assertThat(scalar(stack, "SELECT order_number FROM ticket_program.d_seat WHERE id=910201")).isEqualTo(order);
        checkExpiredPayment(stack, order, buyers.get(winner));
    }

    private void checkExpiredPayment(TicketStack stack, String order, CommerceIT.Buyer owner) throws Exception {
        update(stack, "UPDATE " + orderTable(order, "d_order")
                + " SET expire_at='2000-01-01 00:00:00' WHERE order_number='" + order + "'");
        var direct = stack.post("gateway", "/api/pay/payments", owner.token(), Map.of("orderNumber", order));
        var viaOrder = stack.post("gateway", ORDERS + "/" + order + "/pay", owner.token(), Map.of());
        assertThat(direct.json().path("code").asInt()).isEqualTo(40902);
        assertThat(viaOrder.json().path("code").asInt()).isEqualTo(40902);
    }

    private void verifyRefundOwnership(TicketStack stack, String order, CommerceIT.Buyer owner,
                                       CommerceIT.Buyer other) throws Exception {
        stack.post("gateway", ORDERS + "/" + order + "/pay", owner.token(), Map.of()).data();
        var rejected = stack.post("gateway", "/api/pay/refunds", other.token(),
                Map.of("orderNumber", order, "reason", "ownership regression"));
        assertThat(rejected.json().path("code").asInt()).isEqualTo(40300);
    }

    private void checkDependencyFailureAndRetry(TicketStack stack) throws Exception {
        // 前面的名额/座位竞争会让部分买家留下占用中的限购额度，这里用新买家隔离依赖失败重试场景
        var buyer = register(stack, 8);
        var attempt = new Attempt(buyer, 9101, "NONE", List.of(), UUID.randomUUID().toString());
        stack.stop("user");
        var failed = attempt.send(stack);
        assertThat(failed.status()).isEqualTo(500);
        assertThat(failed.json().path("code").asInt()).isEqualTo(50001);

        String requests = IntStream.range(0, 8).
                mapToObj(shard -> "SELECT order_number FROM ticket_order_%d.d_order_request_%d".
                        formatted(shard / 4, shard % 4) + " WHERE client_token = '" + attempt.token() + "'").
                collect(Collectors.joining(" UNION ALL "));
        // 准入前先固定订单号，依赖失败不能占用额度或库存。
        String original = scalar(stack, requests);
        assertThat(original).matches("[0-9]+");
        assertThat(scalar(stack, "SELECT state FROM " + orderTable(original, "d_order_request")
                + " WHERE order_number='" + original + "'")).isEqualTo("ADMITTING");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_order_0.d_ticket_quota_holder WHERE order_number='"
                + original + "'")).isEqualTo("0");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_program.d_stock_log WHERE order_number='"
                + original + "'")).isEqualTo("0");
        assertThat(scalar(stack, "SELECT remain_stock FROM ticket_program.d_ticket_category WHERE id=9101")).isEqualTo("1");

        stack.restartBenchmarkService("user");
        var retried = attempt.send(stack);
        assertThat(retried.data().path("orderNumber").asText()).isEqualTo(original);
        String order = retried.data().path("orderNumber").asText();
        awaitOrder(stack, order);
        assertThat(attempt.send(stack).data().path("orderNumber").asText()).isEqualTo(order);
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_program.d_stock_log WHERE order_number='" + order
                + "' AND type=1")).isEqualTo("1");
    }

    private void awaitOrder(TicketStack stack, String order) throws Exception {
        awaitRow(stack, "1", "SELECT COUNT(*) FROM " + orderTable(order, "d_order") + " WHERE order_number='" + order + "'");
    }

    private String orderTable(String order, String table) {
        int gene = Integer.parseInt(order.substring(order.length() - 4));
        return "ticket_order_%d.%s_%d".formatted(gene / 4 % 2, table, gene % 4);
    }

    private List<TicketStack.HttpResult> race(TicketStack stack, List<Attempt> attempts) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new CountDownLatch(1);
            List<Future<TicketStack.HttpResult>> pending = attempts.stream().map(attempt -> executor.submit(() -> {
                start.await();
                return attempt.send(stack);
            })).toList();
            start.countDown();
            List<TicketStack.HttpResult> results = new ArrayList<>();
            for (var future : pending) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private record Attempt(CommerceIT.Buyer buyer, long category, String mode, List<String> seats, String token) {
        TicketStack.HttpResult send(TicketStack stack) throws Exception {
            return stack.post("gateway", ORDERS, buyer.token(), Map.of("programId", "1001", "showTimeId", "3001",
                    "categoryId", Long.toString(category), "quantity", 1, "ticketUserIds", List.of(buyer.ticketUserId()),
                    "clientToken", token, "seatMode", mode, "seatNos", seats));
        }
    }
}
