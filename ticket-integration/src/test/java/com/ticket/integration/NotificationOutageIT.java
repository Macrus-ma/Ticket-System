package com.ticket.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.ticket.integration.CommerceIT.awaitRow;
import static com.ticket.integration.CommerceIT.register;
import static com.ticket.integration.CommerceIT.scalar;
import static com.ticket.integration.CommerceIT.update;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * MQ 故障集成测试：broker 停机期间支付与出票保持成功，事件留在交易发件箱；
 * broker 恢复后由退避任务补发，通知中心最终消费并完成站外投递。
 */
class NotificationOutageIT {

    @TempDir(cleanup = CleanupMode.ON_SUCCESS)
    Path work;

    @Test
    @DisplayName("RabbitMQ 不可用时支付出票不回滚，Outbox 在 broker 恢复后补发通知")
    void paymentSurvivesBrokerOutage() throws Exception {
        try (TicketStack stack = new TicketStack(work)) {
            stack.startWithNotification();
            update(stack, """
                    UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001
                    """);
            update(stack, """
                    INSERT INTO ticket_program.d_seat
                    (id,program_id,category_id,show_time_id,seat_no,row_no,col_no,area,price)
                    VALUES (11001,1001,2001,3001,'A-01',1,1,'Test',680)
                    """);
            CommerceIT.Buyer buyer = register(stack, 1);
            var create = stack.post("gateway", "/api/order/orders", buyer.token(), Map.of(
                    "programId", "1001", "showTimeId", "3001", "categoryId", "2001", "quantity", 1,
                    "ticketUserIds", List.of(buyer.ticketUserId()), "clientToken", UUID.randomUUID().toString(),
                    "seatMode", "SPECIFIC", "seatNos", List.of("A-01")));
            String order = create.data().path("orderNumber").asText();
            awaitOrderStatus(stack, buyer, order, 1);
            var pay = stack.post("gateway", "/api/order/orders/" + order + "/pay", buyer.token(), Map.of());
            String outOrderNo = pay.data().path("outOrderNo").asText();
            assertThat(outOrderNo).as(pay.json().toString()).isNotBlank();

            String eventId = "TICKET_ISSUED:" + order;
            stack.pauseRabbitMq();
            var callback = stack.post("gateway", "/api/pay/callback/mock", buyer.token(), Map.of(
                    "outOrderNo", outOrderNo, "amount", 680, "tradeNumber", "OUTAGE-" + order));
            callback.data();
            awaitOrderStatus(stack, buyer, order, 3);
            awaitRow(stack, "1", "SELECT COUNT(*) FROM ticket_order_0.d_ticket WHERE order_number='" + order + "'");
            TicketStack.await("MQ 停机期间 Outbox 保留重试", Duration.ofSeconds(45), () -> {
                try {
                    String[] parts = scalar(stack, "SELECT CONCAT(status,':',attempts)"
                            + " FROM ticket_order_0.d_trade_notification_outbox WHERE event_id='"
                            + eventId + "'").split(":");
                    return parts.length == 2 && "0".equals(parts[0]) && Integer.parseInt(parts[1]) >= 1;
                } catch (Exception e) {
                    return false;
                }
            });
            assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification"
                    + " WHERE event_id='" + eventId + "'")).isEqualTo("0");

            String outbox = " FROM ticket_order_0.d_trade_notification_outbox WHERE event_id='" + eventId + "'";
            String pending = scalar(stack, "SELECT COUNT(*)" + outbox + " AND status=0");
            assertThat(pending).isEqualTo("1");
            long recoveryStarted = System.nanoTime();
            stack.resumeRabbitMq();
            TicketStack.await("broker 恢复后补发通知", Duration.ofSeconds(120), () -> {
                try {
                    return "1".equals(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification"
                            + " WHERE event_id='" + eventId + "'"));
                } catch (Exception e) {
                    return false;
                }
            });
            long recoveryMs = (System.nanoTime() - recoveryStarted) / 1_000_000;
            awaitRow(stack, "1", "SELECT status" + outbox);
            String age = scalar(stack, "SELECT TIMESTAMPDIFF(MICROSECOND,create_time,sent_at) DIV 1000" + outbox);
            assertThat(Long.parseLong(age)).isNotNegative();
            System.out.printf("Outbox outage pending=%s recoveredPending=0 ageMs=%s resumeToInboxMs=%d%n",
                    pending, age, recoveryMs);
            awaitRow(stack, "2:2", "SELECT CONCAT(COUNT(*),':',COALESCE(SUM(status=1),0))"
                    + " FROM ticket_notification.d_notification_delivery WHERE event_id='" + eventId + "'");
            assertThat(stack.get("gateway", "/api/order/orders/" + order, buyer.token()).
                    data().path("status").asInt()).isEqualTo(3);
        }
    }

    private void awaitOrderStatus(TicketStack stack, CommerceIT.Buyer buyer, String order, int status)
            throws InterruptedException {
        TicketStack.await(order + " 状态 " + status, Duration.ofSeconds(35), () -> {
            try {
                return stack.get("gateway", "/api/order/orders/" + order, buyer.token()).
                        data().path("status").asInt() == status;
            } catch (Exception e) {
                return false;
            }
        });
    }
}
