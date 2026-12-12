package com.ticket.integration;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.fasterxml.jackson.databind.JsonNode;
import com.ticket.common.web.security.ServiceIdentity;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CommerceIT {
    @TempDir(cleanup = CleanupMode.ON_SUCCESS)
    Path work;

    @Test
    void buysPaysAndRefundsThroughGateway() throws Exception {
        try (TicketStack stack = new TicketStack(work)) {
            stack.start(false);
            verifyServiceIdentity(stack);
            update(stack, """
                    UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001
                    """);
            update(stack, """
                    INSERT INTO ticket_program.d_seat
                    (id,program_id,category_id,show_time_id,seat_no,row_no,col_no,area,price)
                    VALUES (11001,1001,2001,3001,'A-01',1,1,'Test',680)
                    """);
            Buyer buyer = register(stack, 1);

            TicketStack.HttpResult create = stack.post("gateway", "/api/order/orders", buyer.token(), Map.of(
                    "programId", "1001", "showTimeId", "3001", "categoryId", "2001", "quantity", 1,
                    "ticketUserIds", List.of(buyer.ticketUserId()), "clientToken", UUID.randomUUID().toString(),
                    "seatMode", "SPECIFIC", "seatNos", List.of("A-01")));
            String order = create.data().path("orderNumber").asText();
            assertTrue(order.matches("[0-9]+"), create.json()::toString);
            awaitStatus(stack, buyer, order, 1);
            assertEquals("1:999:1", stockSnapshot(stack, order, 1));
            assertKafkaEvent(stack, order, create.traceId());

            var pay = stack.post("gateway", orderPath(order) + "/pay", buyer.token(), Map.of());
            String outOrderNo = pay.data().path("outOrderNo").asText();
            assertFalse(outOrderNo.isBlank(), pay.json()::toString);
            var callback = stack.post("gateway", "/api/pay/callback/mock", buyer.token(), Map.of(
                    "outOrderNo", outOrderNo, "amount", 680, "tradeNumber", "IT-" + order));
            callback.data();
            awaitStatus(stack, buyer, order, 3);
            awaitRow(stack, "2", "SELECT sell_status FROM ticket_program.d_seat WHERE id=11001");

            var refund = stack.post("gateway", "/api/pay/refunds", buyer.token(), Map.of(
                    "orderNumber", order, "amount", 680, "reason", "integration test"));
            refund.data();
            awaitStatus(stack, buyer, order, 4);
            awaitRow(stack, "1:1000:0", stockQuery(order, 2));
            int gene = Integer.parseInt(order.substring(order.length() - 4));
            awaitRow(stack, "2:1", "SELECT CONCAT(status,':',order_synchronized) FROM ticket_pay_"
                    + (gene / 2 % 2) + ".d_refund_bill_" + (gene % 2) + " WHERE order_number='" + order + "'");
            assertEquals("4:2", scalar(stack, "SELECT CONCAT(status,':',version) FROM ticket_order_"
                    + (gene / 4 % 2) + ".d_order_" + (gene % 4) + " WHERE order_number='" + order + "'"));

            awaitTrace(stack, create.traceId(), Set.of("ticket-gateway", "ticket-order-service",
                    "ticket-program-service", "ticket-user-service"));
            awaitTrace(stack, pay.traceId(), Set.of("ticket-gateway", "ticket-order-service", "ticket-pay-service"));
            awaitTrace(stack, callback.traceId(), Set.of("ticket-gateway", "ticket-pay-service",
                    "ticket-order-service", "ticket-program-service"));
            awaitTrace(stack, refund.traceId(), Set.of("ticket-gateway", "ticket-pay-service",
                    "ticket-order-service", "ticket-program-service"));
        }
    }

    private void verifyServiceIdentity(TicketStack stack) throws Exception {
        String route = "/internal/programs/1001";
        assertEquals(403, stack.get("program", route, null).status());
        var caller = new ServiceIdentity("ticket-integration",
                stack.identities().resolve("private/ticket-integration.key").toString(), "");
        var key = Base64.getDecoder().decode(Files.readString(stack.identities().resolve("private/ticket-integration.key")));
        var privateKey = (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(key));
        var signer = Algorithm.RSA256(null, privateKey);
        Instant now = Instant.now();
        for (String invalid : List.of(caller.tokenFor("ticket-pay-service"),
                serviceToken(signer, "ticket-integration", now.minusSeconds(90), now.minusSeconds(30)),
                serviceToken(signer, "ticket-integration", now, now.plusSeconds(600)),
                serviceToken(signer, "ticket-order-service", now, now.plusSeconds(60)))) {
            var request = stack.request("program", route, null).header("X-Service-Token", invalid).GET();
            assertEquals(403, stack.send(request).status());
        }
        var signed = stack.request("program", route, null)
                .header("X-Service-Token", caller.tokenFor("ticket-program-service")).GET();
        assertEquals("1001", stack.send(signed).data().path("id").asText());
    }

    private String serviceToken(Algorithm signer, String issuer, Instant issuedAt, Instant expiresAt) {
        return JWT.create().withIssuer(issuer).withAudience("ticket-program-service")
                .withIssuedAt(issuedAt).withExpiresAt(expiresAt).sign(signer);
    }

    static Buyer register(TicketStack stack, int index) throws Exception {
        String email = "buyer" + index + "@example.test";
        String password = UUID.randomUUID().toString().substring(0, 16) + "a1";
        stack.post("gateway", "/api/user/auth/register", null, Map.of("email", email, "password", password)).data();
        String token = stack.post("gateway", "/api/user/auth/login", null, Map.of("account", email, "password", password))
                .data().path("token").asText();
        var ticket = stack.post("gateway", "/api/user/ticket-users", token, Map.of(
                "name", "Fixture " + index, "idType", 2, "idNumber", "IT" + UUID.randomUUID().toString().substring(0, 8)));
        return new Buyer(token, ticket.data().path("id").asText());
    }

    private void assertKafkaEvent(TicketStack stack, String order, String traceId) {
        try (var consumer = new KafkaConsumer<String, String>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, stack.kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, UUID.randomUUID().toString(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"),
                new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of("order-create"));
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (System.nanoTime() < deadline) {
                for (var record : consumer.poll(Duration.ofMillis(500))) {
                    if (order.equals(record.key())) {
                        var parent = record.headers().lastHeader("traceparent");
                        assertNotNull(parent, "Kafka 下单消息缺少 W3C 上下文");
                        assertTrue(new String(parent.value(), StandardCharsets.UTF_8).contains(traceId));
                        return;
                    }
                }
            }
            fail("Kafka 未收到订单事件 " + order);
        }
    }

    private void awaitTrace(TicketStack stack, String traceId, Set<String> expected) throws Exception {
        assertTrue(traceId.matches("[0-9a-f]{32}"), "响应缺少 W3C traceId：" + traceId);
        Set<String> services = new HashSet<>();
        TicketStack.await("追踪 " + traceId + " 应包含 " + expected, Duration.ofSeconds(25), () -> {
            try {
                JsonNode trace = stack.trace(traceId);
                trace.path("processes").elements().forEachRemaining(process -> services.add(process.path("serviceName").asText()));
                return services.containsAll(expected);
            } catch (Exception e) {
                return false;
            }
        });
    }

    private void awaitStatus(TicketStack stack, Buyer buyer, String order, int status) throws InterruptedException {
        TicketStack.await(order + " 状态 " + status, Duration.ofSeconds(35), () -> {
            try {
                return stack.get("gateway", orderPath(order), buyer.token()).data().path("status").asInt() == status;
            } catch (IOException | InterruptedException e) {
                return false;
            }
        });
    }

    private String orderPath(String order) {
        return "/api/order/orders/" + order;
    }

    private String stockSnapshot(TicketStack stack, String order, int type) throws Exception {
        return scalar(stack, stockQuery(order, type));
    }

    private String stockQuery(String order, int type) {
        return "SELECT CONCAT((SELECT COUNT(*) FROM ticket_program.d_stock_log WHERE order_number='"
                + order + "' AND type=" + type + "),':',remain_stock,':',"
                + "(SELECT sell_status FROM ticket_program.d_seat WHERE id=11001))"
                + " FROM ticket_program.d_ticket_category WHERE id=2001";
    }

    static void update(TicketStack stack, String sql) throws Exception {
        try (var connection = stack.database(); var statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    static String scalar(TicketStack stack, String sql) throws Exception {
        try (var connection = stack.database(); var statement = connection.createStatement(); var rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : "";
        }
    }

    private void awaitRow(TicketStack stack, String expected, String sql) throws InterruptedException {
        TicketStack.await(sql, Duration.ofSeconds(30), () -> {
            try {
                return expected.equals(scalar(stack, sql));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    record Buyer(String token, String ticketUserId) {
    }
}
