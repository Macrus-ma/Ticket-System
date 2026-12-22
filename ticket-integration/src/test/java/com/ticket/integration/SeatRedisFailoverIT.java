package com.ticket.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.ticket.integration.CommerceIT.*;
import static org.assertj.core.api.Assertions.assertThat;

class SeatRedisFailoverIT {
    @TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.ON_SUCCESS)
    Path work;

    private void verifyFailedReplay(TicketStack stack, TradeRedisFixture redis, Buyer buyer) throws Exception {
        String path = "/api/order/orders";
        var body = new java.util.HashMap<String, Object>(Map.of(
                "programId", "1001", "showTimeId", "3001", "categoryId", "62001",
                "seatMode", "SPECIFIC", "seatNos", List.of("test-seat"), "quantity", 1,
                "ticketUserIds", List.of(buyer.ticketUserId()), "clientToken", "busy-replay"));
        redis.occupyTestSeat();
        var conflict = stack.post("gateway", path, buyer.token(), body);
        assertThat(conflict.json().path("code").asInt()).isEqualTo(40900);
        redis.releaseTestSeat();
        var replay = stack.post("gateway", path, buyer.token(), body).data();
        assertThat(replay.path("failureCode").asInt()).isEqualTo(40900);
        body.put("seatNos", List.of("changed-seat"));
        assertThat(stack.post("gateway", path, buyer.token(), body).json().path("code").asInt()).isEqualTo(40900);
    }

    @Test
    void stockRemainsAuthoritativeDuringTradeRedisFailover() throws Exception {
        // 只切断交易服务的 Redis，避免网关会话检查先失败，掩盖库存兜底路径。
        try (var redis = new TradeRedisFixture(); var stack = new TicketStack(work)) {
            stack.start(true, false, Map.of("trade", redis.arguments()));
            update(stack, "UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001");
            update(stack, "UPDATE ticket_order_0.d_risk_rule SET enabled=0");
            List<Buyer> buyers = new ArrayList<>();
            for (int n = 0; n < 30; n++) {
                buyers.add(register(stack, n));
            }
            SeatRace.run(stack, buyers.subList(0, 10), 62001, 1, null);
            verifyFailedReplay(stack, redis, buyers.getFirst());
            long started = System.nanoTime();
            redis.stopPrimary();
            SeatRace.run(stack, buyers.subList(10, 20), 62002, 1, null);
            var errors = stack.get("trade", "/actuator/metrics/ticket.order.seat.precheck?tag=result:fallback", null);
            assertThat(errors.json().at("/measurements/0/value").asInt()).isPositive();
            redis.awaitPromotion();
            long promoted = System.nanoTime();
            // 选主完成和应用连接恢复是两个事件。健康检查通过后仍要用真实订单验证预检查。
            TicketStack.await("交易服务重新连上 Redis", java.time.Duration.ofSeconds(45), () -> {
                try {
                    return "UP".equals(stack.get("trade", "/actuator/health", null).json().
                            at("/components/redis/status").asText());
                } catch (java.io.IOException e) {
                    return false;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            });
            System.out.printf("Observed promotion %.2fs, Redis health UP %.2fs%n",
                    (promoted - started) / 1e9, (System.nanoTime() - started) / 1e9);
            var before = stack.get("trade", "/actuator/metrics/ticket.order.seat.precheck?tag=result:free", null);
            SeatRace.run(stack, buyers.subList(20, 30), 62003, 1, null);
            var after = stack.get("trade", "/actuator/metrics/ticket.order.seat.precheck?tag=result:free", null);
            assertThat(after.json().at("/measurements/0/value").asInt()).
                    isGreaterThan(before.json().at("/measurements/0/value").asInt());
        }
    }
}
