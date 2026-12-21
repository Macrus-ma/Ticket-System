package com.ticket.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SMTP 端到端集成测试：真实通知服务进程使用 Spring Mail 连接 MailHog，
 * 验证事件消费、用户服务联系方式查询、真实收件人快照与邮件投递。
 */
class NotificationSmtpIT {

    @TempDir(cleanup = CleanupMode.ON_SUCCESS)
    Path work;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    @Test
    @DisplayName("支付出票事件通过 SMTP 发送到用户真实邮箱并由 MailHog 接收")
    void sendsIssuedEmailThroughSmtpToRealUserMailbox() throws Exception {
        try (GenericContainer<?> mailhog = new GenericContainer<>("mailhog/mailhog:v1.0.1").
                withExposedPorts(1025, 8025).
                waitingFor(Wait.forHttp("/api/v2/messages").forPort(8025));
             TicketStack stack = new TicketStack(work)) {
            mailhog.start();
            stack.startWithNotification(Map.of("notification", List.of(
                    "--ticket.notification.channels.email.provider=smtp",
                    "--ticket.notification.channels.email.from=no-reply@example.test",
                    "--spring.mail.host=" + mailhog.getHost(),
                    "--spring.mail.port=" + mailhog.getMappedPort(1025))));
            CommerceIT.update(stack, """
                    UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001
                    """);
            CommerceIT.update(stack, """
                    INSERT INTO ticket_program.d_seat
                    (id,program_id,category_id,show_time_id,seat_no,row_no,col_no,area,price)
                    VALUES (11001,1001,2001,3001,'A-01',1,1,'Test',680)
                    """);
            String email = "buyer1@example.test";
            CommerceIT.Buyer buyer = CommerceIT.register(stack, 1);
            assertThat(CommerceIT.scalar(stack, "SELECT email FROM ticket_user.d_user WHERE email='" + email + "'")).
                    isEqualTo(email);

            TicketStack.HttpResult create = stack.post("gateway", "/api/order/orders", buyer.token(), Map.of(
                    "programId", "1001", "showTimeId", "3001", "categoryId", "2001", "quantity", 1,
                    "ticketUserIds", List.of(buyer.ticketUserId()), "clientToken", UUID.randomUUID().toString(),
                    "seatMode", "SPECIFIC", "seatNos", List.of("A-01")));
            String order = create.data().path("orderNumber").asText();
            awaitOrderStatus(stack, buyer, order, 1);
            var pay = stack.post("gateway", "/api/order/orders/" + order + "/pay", buyer.token(), Map.of());
            String outOrderNo = pay.data().path("outOrderNo").asText();
            stack.post("gateway", "/api/pay/callback/mock", buyer.token(), Map.of(
                    "outOrderNo", outOrderNo, "amount", 680, "tradeNumber", "IT-" + order));
            awaitOrderStatus(stack, buyer, order, 3);

            CommerceIT.awaitRow(stack, "1:" + email,
                    "SELECT CONCAT(status,':',recipient) FROM ticket_notification.d_notification_delivery"
                            + " WHERE event_id='TICKET_ISSUED:" + order + "' AND channel='EMAIL'");
            TicketStack.await("MailHog 收到真实邮箱邮件", Duration.ofSeconds(30), () -> {
                try {
                    String body = http.send(HttpRequest.newBuilder(URI.create(
                                    "http://" + mailhog.getHost() + ":" + mailhog.getMappedPort(8025)
                                            + "/api/v2/messages")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()).body();
                    return body.contains(email);
                } catch (IOException | InterruptedException e) {
                    return false;
                }
            });
        }
    }

    private void awaitOrderStatus(TicketStack stack, CommerceIT.Buyer buyer, String order, int status)
            throws InterruptedException {
        TicketStack.await("订单状态 " + status, Duration.ofSeconds(30), () -> {
            try {
                return stack.get("gateway", "/api/order/orders/" + order, buyer.token()).
                        data().path("status").asInt() == status;
            } catch (IOException | InterruptedException e) {
                return false;
            }
        });
    }
}
