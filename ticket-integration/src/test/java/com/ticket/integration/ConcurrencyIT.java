package com.ticket.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpRequest;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
                buyers.add(register(stack, index));
            }
            checkRateLimitBudgets(stack, buyers.get(0), buyers.get(1));
            seedStock(stack);
            checkStockContention(stack, buyers);
            checkSeatContention(stack, buyers.subList(0, 2));
        }
    }

    private void checkRateLimitBudgets(TicketStack stack, CommerceIT.Buyer first, CommerceIT.Buyer second)
            throws Exception {
        stack.get("gateway", PROGRAMS, null).data();
        stack.get("gateway", PROGRAMS, "invalid-token").data();
        assertThat(stack.send(stack.request("gateway", PROGRAMS, null).header("X-User-Id", "123").GET()).status())
                .isEqualTo(429);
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
        assertThat(results.stream().map(result -> result.json().path("code").asInt()).toList())
                .containsExactlyInAnyOrder(0, 0, 0, 40903, 40903, 40903, 40903, 40903);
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
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_program.d_stock_log WHERE category_id=9102 AND type=1"))
                .isEqualTo("1");
        assertThat(scalar(stack, "SELECT remain_stock FROM ticket_program.d_ticket_category WHERE id=9102")).isEqualTo("1");
        assertThat(scalar(stack, "SELECT order_number FROM ticket_program.d_seat WHERE id=910201")).isEqualTo(order);
    }

    private void awaitOrder(TicketStack stack, String order) throws Exception {
        int gene = Integer.parseInt(order.substring(order.length() - 4));
        awaitRow(stack, "1", "SELECT COUNT(*) FROM ticket_order_" + (gene / 4 % 2) + ".d_order_"
                + (gene % 4) + " WHERE order_number='" + order + "'");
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
