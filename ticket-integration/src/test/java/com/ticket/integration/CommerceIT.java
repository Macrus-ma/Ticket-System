package com.ticket.integration;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.fasterxml.jackson.databind.JsonNode;
import com.ticket.common.security.identity.ServiceIdentity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 端到端商务链路集成测试：通过网关完成注册/登录、下单、支付回调、退款，
 * 并校验库存流水与跨服务追踪，覆盖服务身份鉴权。
 */
class CommerceIT {
    @TempDir(cleanup = CleanupMode.ON_SUCCESS)
    Path work;

    @Test
    @DisplayName("通过网关完成下单、支付回调与退款并校验库存流水")
    void buysPaysAndRefundsThroughGateway() throws Exception {
        try (TicketStack stack = new TicketStack(work)) {
            stack.startWithNotification();
            verifyServiceIdentity(stack);
            String admin = verifySessions(stack);
            update(stack, """
                    UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001
                    """);
            update(stack, """
                    INSERT INTO ticket_program.d_seat
                    (id,program_id,category_id,show_time_id,seat_no,row_no,col_no,area,price)
                    VALUES (11001,1001,2001,3001,'A-01',1,1,'Test',680)
            """);
            Buyer buyer = register(stack, 1);
            var defaultPreferences = stack.get("gateway", "/api/notification/preferences", buyer.token()).data();
            assertThat(defaultPreferences.path("emailEnabled").asBoolean()).isTrue();
            assertThat(defaultPreferences.path("smsEnabled").asBoolean()).isTrue();

            TicketStack.HttpResult create = stack.post("gateway", "/api/order/orders", buyer.token(), Map.of(
                    "programId", "1001", "showTimeId", "3001", "categoryId", "2001", "quantity", 1,
                    "ticketUserIds", List.of(buyer.ticketUserId()), "clientToken", UUID.randomUUID().toString(),
                    "seatMode", "SPECIFIC", "seatNos", List.of("A-01")));
            String order = create.data().path("orderNumber").asText();
            assertThat(order).as(create.json().toString()).matches("[0-9]+");
            awaitStatus(stack, buyer, order, 1);
            assertThat(stockSnapshot(stack, order, 1)).isEqualTo("1:999:1");

            verifyPaidNotificationValidation(stack, order);
            var pay = stack.post("gateway", orderPath(order) + "/pay", buyer.token(), Map.of());
            String outOrderNo = pay.data().path("outOrderNo").asText();
            assertThat(outOrderNo).as(pay.json().toString()).isNotBlank();
            var reused = stack.post("gateway", "/api/pay/payments", buyer.token(), Map.of("orderNumber", order));
            assertThat(reused.data().path("outOrderNo").asText()).isEqualTo(outOrderNo);
            var callback = stack.post("gateway", "/api/pay/callback/mock", buyer.token(), Map.of(
                    "outOrderNo", outOrderNo, "amount", 680, "tradeNumber", "IT-" + order));
            callback.data();
            awaitStatus(stack, buyer, order, 3);
            awaitRow(stack, "2", "SELECT sell_status FROM ticket_program.d_seat WHERE id=11001");
            awaitRow(stack, "1", "SELECT COUNT(*) FROM ticket_notification.d_notification");
            TicketStack.await("出票成功站内信", Duration.ofSeconds(30), () -> {
                try {
                    JsonNode page = stack.get("gateway", "/api/notification/notifications", buyer.token()).data();
                    return page.path("total").asLong() >= 1
                            && "出票成功".equals(page.path("records").path(0).path("title").asText());
                } catch (IOException | InterruptedException e) {
                    return false;
                }
            });
            var unread = stack.get("gateway", "/api/notification/notifications/unread-count", buyer.token()).data();
            assertThat(unread.path("count").asLong()).isEqualTo(1);
            long notificationId = stack.get("gateway", "/api/notification/notifications", buyer.token()).
                    data().path("records").path(0).path("id").asLong();
            assertThat(stack.post("gateway", "/api/notification/notifications/" + notificationId + "/read",
                    buyer.token(), Map.of()).status()).isEqualTo(200);
            assertThat(stack.get("gateway", "/api/notification/notifications/unread-count", buyer.token()).
                    data().path("count").asLong()).isZero();
            awaitRow(stack, "2:2", "SELECT CONCAT(COUNT(*),':',COALESCE(SUM(status=1),0))"
                    + " FROM ticket_notification.d_notification_delivery WHERE event_id='TICKET_ISSUED:" + order + "'");
            assertThat(put(stack, "/api/notification/preferences", buyer.token(),
                    Map.of("emailEnabled", true, "smsEnabled", false)).status()).isEqualTo(200);
            var preferences = stack.get("gateway", "/api/notification/preferences", buyer.token()).data();
            assertThat(preferences.path("emailEnabled").asBoolean()).isTrue();
            assertThat(preferences.path("smsEnabled").asBoolean()).isFalse();

            int gene = Integer.parseInt(order.substring(order.length() - 4));
            String refundTable = "ticket_pay_" + (gene / 2 % 2) + ".d_refund_bill_" + (gene % 2);
            awaitRow(stack, "1", "SELECT COUNT(*) FROM ticket_order_0.d_ticket WHERE order_number='" + order + "'");
            String ticketCode = scalar(stack, "SELECT ticket_code FROM ticket_order_0.d_ticket WHERE order_number='" + order + "'");
            assertThat(ticketCode).hasSize(16);
            var refund = stack.post("gateway", "/api/ticket/tickets/" + ticketCode + "/refund",
                    buyer.token(), Map.of());
            String refundNo = refund.data().path("refundNo").asText();
            assertThat(refundNo).as(refund.json().toString()).isNotBlank();
            awaitStatus(stack, buyer, order, 4);
            awaitRow(stack, "1:1000:0", stockQuery(order, 2));
            awaitRow(stack, "2:0", "SELECT CONCAT(status,':',order_synchronized) FROM " + refundTable
                    + " WHERE order_number='" + order + "'");
            awaitRow(stack, "2", "SELECT COUNT(*) FROM ticket_notification.d_notification");
            TicketStack.await("退票成功站内信", Duration.ofSeconds(30), () -> {
                try {
                    JsonNode page = stack.get("gateway", "/api/notification/notifications", buyer.token()).data();
                    return page.path("total").asLong() >= 2
                            && "退款成功".equals(page.path("records").path(0).path("title").asText());
                } catch (IOException | InterruptedException e) {
                    return false;
                }
            });
            assertThat(stack.get("gateway", "/api/notification/notifications/unread-count", buyer.token()).
                    data().path("count").asLong()).isEqualTo(1);
            awaitRow(stack, "1:1", "SELECT CONCAT(COUNT(*),':',COALESCE(SUM(status=1),0))"
                    + " FROM ticket_notification.d_notification_delivery WHERE event_id='TICKET_REFUNDED:"
                    + refundNo + "'");
            assertThat(scalar(stack, "SELECT channel FROM ticket_notification.d_notification_delivery"
                    + " WHERE event_id='TICKET_REFUNDED:" + refundNo + "'")).isEqualTo("EMAIL");
            assertThat(stack.get("gateway", "/api/notification/admin/dead-letters", buyer.token()).status()).
                    isEqualTo(403);
            assertThat(stack.get("gateway", "/api/notification/admin/audits", buyer.token()).status()).
                    isEqualTo(403);
            var adminPage = stack.sendRaw(stack.request("gateway", "/api/notification/admin/index.html", admin).GET());
            assertThat(adminPage.statusCode()).isEqualTo(200);
            assertThat(adminPage.body()).contains("通知死信管理");
            assertThat(adminPage.body()).contains("失败投递");
            assertThat(adminPage.body()).contains("管理操作审计");
            assertThat(adminPage.body()).contains("数据保留清理");
            long buyerUserId = stack.get("gateway", "/api/user/me", buyer.token()).
                    data().path("id").asLong();
            long adminUserId = stack.get("gateway", "/api/user/me", admin).
                    data().path("id").asLong();
            assertThat(scalar(stack, "SELECT CONCAT(before_state, '|', after_state, '|', result)"
                    + " FROM ticket_notification.d_notification_audit WHERE action='PREFERENCE_UPDATE'"
                    + " AND operator_id=" + buyerUserId + " AND target_id='" + buyerUserId + "'")).
                    isEqualTo("emailEnabled=true,smsEnabled=true|emailEnabled=true,smsEnabled=false|SUCCESS");
            try (NotificationSseProbe sse = NotificationSseProbe.open(stack.url("gateway"), buyer.token())) {
                assertThat(sse.nextUnread(10)).isEqualTo("1");
                long refundNotificationId = stack.get("gateway", "/api/notification/notifications", buyer.token()).
                        data().path("records").path(0).path("id").asLong();
                assertThat(stack.post("gateway", "/api/notification/notifications/" + refundNotificationId + "/read",
                        buyer.token(), Map.of()).status()).isEqualTo(200);
                assertThat(sse.nextUnread(10)).isEqualTo("0");

                long deadLetterId = 987654321012345678L;
                String replayEventId = "TICKET_ISSUED:IT-REPLAY-" + UUID.randomUUID();
                String replayOrder = "REPLAY-" + UUID.randomUUID();
                String replayMessage = """
                        {"eventId":"%s","type":"TICKET_ISSUED","userId":%d,"orderNumber":"%s",
                         "occurredAt":"2026-12-19T19:00:00","payload":{"programId":1001,"programTitle":"回放测试",
                         "venueName":"大剧院","showTime":"2026-12-20T19:30:00","categoryName":"VIP","quantity":1,
                         "totalAmount":100.00,"payTime":"2026-12-19T18:00:00"}}
                        """.formatted(replayEventId, buyerUserId, replayOrder);
                insertDeadLetter(stack, deadLetterId, replayEventId, replayOrder, buyerUserId, replayMessage);
                String outbox = "ticket_order_0.d_trade_notification_outbox";
                String issued = " WHERE event_id='TICKET_ISSUED:" + order + "'";
                stack.setNotificationBinding(false);
                try {
                    // Broker 可以确认接收但没有队列匹配，两种发布都必须识别退回。
                    update(stack, "UPDATE " + outbox + " SET status=0,next_retry_at='2000-01-01'" + issued);
                    awaitRow(stack, "1", "SELECT COUNT(*) FROM " + outbox + issued
                            + " AND attempts>0 AND status=0 AND last_error LIKE '%NO_ROUTE%'");
                    var returned = stack.post("gateway", "/api/notification/admin/dead-letters/" + deadLetterId
                            + "/replay", admin, Map.of());
                    assertThat(returned.json().path("code").asInt()).isNotZero();
                    assertThat(scalar(stack, "SELECT status FROM ticket_notification.d_notification_dead_letter WHERE id="
                            + deadLetterId)).isEqualTo("0");
                    assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification_audit"
                            + " WHERE action='DEAD_LETTER_REPLAY' AND result='FAILED' AND target_id='"
                            + deadLetterId + "'")).isEqualTo("1");
                } finally {
                    stack.setNotificationBinding(true);
                }
                awaitRow(stack, "1", "SELECT status FROM " + outbox + issued);
                assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification" + issued)).isEqualTo("1");
                assertThat(stack.post("gateway", "/api/notification/admin/dead-letters/" + deadLetterId + "/replay",
                        admin, Map.of()).status()).isEqualTo(200);
                assertThat(sse.nextUnread(10)).isEqualTo("1");
                awaitRow(stack, "1", "SELECT status FROM ticket_notification.d_notification_dead_letter WHERE id="
                        + deadLetterId);
                awaitRow(stack, "1", "SELECT COUNT(*) FROM ticket_notification.d_notification"
                        + " WHERE event_id='" + replayEventId + "'");

                // 把同一条有效消息再重放一次：消费端应按 eventId 幂等跳过，通知数不增加。
                update(stack, "UPDATE ticket_notification.d_notification_dead_letter SET status=0 WHERE id="
                        + deadLetterId);
                assertThat(stack.post("gateway", "/api/notification/admin/dead-letters/" + deadLetterId + "/replay",
                        admin, Map.of()).status()).isEqualTo(200);
                awaitRow(stack, "1", "SELECT status FROM ticket_notification.d_notification_dead_letter WHERE id="
                        + deadLetterId);
                awaitRow(stack, "1", "SELECT COUNT(*) FROM ticket_notification.d_notification"
                        + " WHERE event_id='" + replayEventId + "'");
                assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification_audit"
                        + " WHERE action='DEAD_LETTER_REPLAY' AND result='SUCCESS' AND operator_id="
                        + adminUserId + " AND target_id='" + deadLetterId + "' AND before_state='PENDING'"
                        + " AND after_state='REPLAYED'")).isEqualTo("2");
                TicketStack.await("通知重复消费指标", Duration.ofSeconds(30), () -> {
                    try {
                        var metric = stack.get("notification",
                                "/actuator/metrics/ticket.notification.consume?tag=outcome:duplicate"
                                        + "&tag=event_type:TICKET_ISSUED", null);
                        return metric.status() == 200
                                && metric.json().path("measurements").path(0).path("value").asDouble() >= 1;
                    } catch (Exception e) {
                        return false;
                    }
                });
                JsonNode replayAudits = stack.get("gateway",
                        "/api/notification/admin/audits?action=DEAD_LETTER_REPLAY&result=SUCCESS", admin).data();
                assertThat(replayAudits.path("total").asLong()).isGreaterThanOrEqualTo(2);
                boolean replayAuditFound = false;
                for (JsonNode audit : replayAudits.path("records")) {
                    if (audit.path("targetId").asText().equals(String.valueOf(deadLetterId))) {
                        replayAuditFound = true;
                        assertThat(audit.path("operatorId").asLong()).isEqualTo(adminUserId);
                        assertThat(audit.path("beforeState").asText()).isEqualTo("PENDING");
                        assertThat(audit.path("afterState").asText()).isEqualTo("REPLAYED");
                    }
                }
                assertThat(replayAuditFound).isTrue();
            }
            assertThat(stack.get("gateway", "/api/notification/admin/dead-letters", admin).
                    data().path("total").asLong()).isGreaterThanOrEqualTo(1);

            long failedDeadLetterId = 987654321012345679L;
            String failedEventId = "TICKET_ISSUED:IT-FAIL-" + UUID.randomUUID();
            String failedMessage = """
                    {"eventId":"%s","type":"TICKET_ISSUED","orderNumber":"FAIL-%s",
                     "occurredAt":"2026-12-19T19:00:00","payload":{"programId":1001,"programTitle":"失败测试",
                     "venueName":"大剧院","showTime":"2026-12-20T19:30:00","categoryName":"VIP","quantity":1,
                     "totalAmount":100.00,"payTime":"2026-12-19T18:00:00"}}
                    """.formatted(failedEventId, failedEventId);
            insertDeadLetter(stack, failedDeadLetterId, failedEventId, failedEventId, buyerUserId, failedMessage, 0);
            assertThat(stack.post("gateway", "/api/notification/admin/dead-letters/" + failedDeadLetterId + "/replay",
                    admin, Map.of()).status()).isEqualTo(200);
            awaitRow(stack, "3:0", "SELECT CONCAT(attempts,':',status)"
                    + " FROM ticket_notification.d_notification_dead_letter WHERE id=" + failedDeadLetterId);
            assertThat(scalar(stack, "SELECT error_message FROM ticket_notification.d_notification_dead_letter"
                    + " WHERE id=" + failedDeadLetterId)).contains("缺少必要字段");
            assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification WHERE event_id='"
                    + failedEventId + "'")).isEqualTo("0");
            assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification_audit"
                    + " WHERE action='DEAD_LETTER_REPLAY' AND result='SUCCESS' AND operator_id="
                    + adminUserId + " AND target_id='" + failedDeadLetterId + "'")).isEqualTo("1");

            assertThat(stack.get("notification", "/actuator/metrics/ticket.notification.consume", null).status()).
                    isEqualTo(200);
            assertThat(stack.get("notification", "/actuator/metrics/ticket.notification.delivery", null).status()).
                    isEqualTo(200);
            assertThat(stack.get("notification", "/actuator/metrics/ticket.notification.dead_letter", null).status()).
                    isEqualTo(200);
            assertThat(stack.get("trade", "/actuator/metrics/ticket.trade.notification.outbox.publish", null).status()).
                    isEqualTo(200);
            assertThat(stack.get("trade",
                    "/actuator/metrics/ticket.trade.notification.outbox.backlog", null).status()).isEqualTo(200);
            assertThat(stack.get("trade",
                    "/actuator/metrics/ticket.trade.notification.outbox.oldest_pending_age_seconds", null).status()).
                    isEqualTo(200);
            assertThat(stack.get("notification",
                    "/actuator/metrics/ticket.notification.delivery.backlog?tag=status:PENDING", null).status()).
                    isEqualTo(200);
            assertThat(stack.get("notification",
                    "/actuator/metrics/ticket.notification.delivery.backlog?tag=status:FAILED", null).status()).
                    isEqualTo(200);
            assertThat(stack.get("notification",
                    "/actuator/metrics/ticket.notification.dead_letter.backlog?tag=status:PENDING", null).status()).
                    isEqualTo(200);

            assertThat(stack.get("gateway", "/api/notification/admin/deliveries", buyer.token()).status()).
                    isEqualTo(403);
            long failedDeliveryNotificationId = Long.parseLong(scalar(stack,
                    "SELECT id FROM ticket_notification.d_notification ORDER BY create_time DESC, id DESC LIMIT 1"));
            long failedDeliveryId = 987654321012345682L;
            String failedDeliveryEventId = "TICKET_ISSUED:IT-DELIVERY-FAIL-" + UUID.randomUUID();
            insertFailedDelivery(stack, failedDeliveryId, failedDeliveryNotificationId, failedDeliveryEventId,
                    buyerUserId);
            TicketStack.await("失败投递管理页", Duration.ofSeconds(30), () -> {
                try {
                    JsonNode page = stack.get("gateway", "/api/notification/admin/deliveries", admin).data();
                    for (JsonNode record : page.path("records")) {
                        if (record.path("id").asLong() == failedDeliveryId
                                && "FAILED".equals(record.path("status").asText())) {
                            return true;
                        }
                    }
                    return false;
                } catch (Exception e) {
                    return false;
                }
            });
            assertThat(stack.post("gateway", "/api/notification/admin/deliveries/" + failedDeliveryId + "/retry",
                    buyer.token(), Map.of()).status()).isEqualTo(403);
            assertThat(stack.post("gateway", "/api/notification/admin/deliveries/" + failedDeliveryId + "/retry",
                    admin, Map.of()).status()).isEqualTo(200);
            awaitRow(stack, "1:1", "SELECT CONCAT(status,':',attempts)"
                    + " FROM ticket_notification.d_notification_delivery WHERE id=" + failedDeliveryId);
            assertThat(stack.post("gateway", "/api/notification/admin/deliveries/" + failedDeliveryId + "/retry",
                    admin, Map.of()).json().path("code").asInt()).isEqualTo(40900);
            assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification_audit"
                    + " WHERE action='FAILED_DELIVERY_RETRY' AND result='SUCCESS' AND operator_id="
                    + adminUserId + " AND target_id='" + failedDeliveryId + "' AND before_state='FAILED'"
                    + " AND after_state='PENDING'")).isEqualTo("1");
            assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification_audit"
                    + " WHERE action='FAILED_DELIVERY_RETRY' AND result='REJECTED' AND operator_id="
                    + adminUserId + " AND target_id='" + failedDeliveryId + "'")).isEqualTo("1");
            assertThat(stack.get("gateway",
                    "/api/notification/admin/audits?action=FAILED_DELIVERY_RETRY&result=REJECTED", admin).
                    data().path("total").asLong()).isGreaterThanOrEqualTo(1);

            long cancelledDeliveryId = 987654321012345683L;
            String cancelledDeliveryEventId = "TICKET_REFUNDED:IT-PREFERENCE-CANCEL-" + UUID.randomUUID();
            insertPendingDelivery(stack, cancelledDeliveryId, failedDeliveryNotificationId, cancelledDeliveryEventId,
                    buyerUserId, "SMS");
            awaitRow(stack, "3:0", "SELECT CONCAT(status,':',attempts)"
                    + " FROM ticket_notification.d_notification_delivery WHERE id=" + cancelledDeliveryId);
            assertThat(scalar(stack, "SELECT last_error FROM ticket_notification.d_notification_delivery"
                    + " WHERE id=" + cancelledDeliveryId)).contains("用户已关闭渠道");
            verifyNotificationRetention(stack, admin, buyer);

            var legacyRejected = stack.post("gateway", "/api/pay/refunds", admin, Map.of("orderNumber", order));
            assertThat(legacyRejected.json().path("code").asInt()).as("已出票订单不能走旧整单退款").isEqualTo(50003);
            var legacyForbidden = stack.post("gateway", "/api/pay/refunds", buyer.token(), Map.of("orderNumber", order));
            assertThat(legacyForbidden.json().path("code").asInt()).as("旧整单退款仅管理员可调用").isEqualTo(40300);
            assertThat(stockSnapshot(stack, order, 2)).isEqualTo("1:1000:0");
            assertThat(scalar(stack, "SELECT CONCAT(status,':',version) FROM ticket_order_"
                    + (gene / 4 % 2) + ".d_order_" + (gene % 4) + " WHERE order_number='" + order + "'")).
                    isEqualTo("4:2");

            awaitTrace(stack, create.traceId(), Set.of("ticket-gateway", "ticket-trade-service",
                    "ticket-program-service", "ticket-user-service"));
            awaitTrace(stack, pay.traceId(), Set.of("ticket-gateway", "ticket-trade-service", "ticket-pay-service"));
            awaitTrace(stack, callback.traceId(), Set.of("ticket-gateway", "ticket-pay-service",
                    "ticket-trade-service", "ticket-program-service"));
            awaitTrace(stack, refund.traceId(), Set.of("ticket-gateway", "ticket-trade-service",
                    "ticket-pay-service", "ticket-program-service"));
            verifyIpLimit(stack);
        }
    }

    private void verifyNotificationRetention(TicketStack stack, String admin, Buyer buyer) throws Exception {
        long oldReadId = 987654321012345700L;
        long currentReadId = 987654321012345701L;
        long unreadId = 987654321012345702L;
        long oldSentDeliveryId = 987654321012345703L;
        long oldCancelledDeliveryId = 987654321012345704L;
        long currentSentDeliveryId = 987654321012345705L;
        long oldFailedDeliveryId = 987654321012345706L;
        long oldPendingDeliveryId = 987654321012345707L;
        long oldDeadLetterId = 987654321012345708L;
        long currentDeadLetterId = 987654321012345709L;
        long oldPendingDeadLetterId = 987654321012345710L;
        long oldAuditId = 987654321012345711L;
        long currentAuditId = 987654321012345712L;
        long oldOutboxId = 987654321012345713L;
        long currentOutboxId = 987654321012345714L;
        long oldPendingOutboxId = 987654321012345715L;

        update(stack, "INSERT INTO ticket_notification.d_notification "
                + "(id, event_id, user_id, type, title, content, order_number, biz_no, occurred_at,"
                + " read_at, create_time, update_time) VALUES (" + oldReadId
                + ", 'RETENTION-OLD-READ', 999999, 'TICKET_ISSUED', '保留测试旧已读', '正文', '', '',"
                + " DATE_SUB(NOW(), INTERVAL 100 DAY), DATE_SUB(NOW(), INTERVAL 100 DAY),"
                + " DATE_SUB(NOW(), INTERVAL 100 DAY), DATE_SUB(NOW(), INTERVAL 100 DAY))");
        update(stack, "INSERT INTO ticket_notification.d_notification "
                + "(id, event_id, user_id, type, title, content, order_number, biz_no, occurred_at,"
                + " read_at, create_time, update_time) VALUES (" + currentReadId
                + ", 'RETENTION-CURRENT-READ', 999999, 'TICKET_ISSUED', '保留测试当前已读', '正文', '', '',"
                + " NOW(), NOW(), NOW(), NOW())");
        update(stack, "INSERT INTO ticket_notification.d_notification "
                + "(id, event_id, user_id, type, title, content, order_number, biz_no, occurred_at,"
                + " read_at, create_time, update_time) VALUES (" + unreadId
                + ", 'RETENTION-OLD-UNREAD', 999999, 'TICKET_ISSUED', '保留测试未读', '正文', '', '',"
                + " DATE_SUB(NOW(), INTERVAL 100 DAY), NULL,"
                + " DATE_SUB(NOW(), INTERVAL 100 DAY), DATE_SUB(NOW(), INTERVAL 100 DAY))");

        update(stack, "INSERT INTO ticket_notification.d_notification_delivery "
                + "(id, notification_id, event_id, user_id, channel, recipient, title, content, status,"
                + " attempts, next_retry_at, last_error, sent_at, create_time, update_time) VALUES ("
                + oldSentDeliveryId + ", " + oldReadId + ", 'RETENTION-OLD-SENT', 999999, 'EMAIL',"
                + " 'retention@test', '保留测试旧已发送', '正文', 1, 1, NOW(3), NULL,"
                + " DATE_SUB(NOW(3), INTERVAL 31 DAY), DATE_SUB(NOW(), INTERVAL 31 DAY),"
                + " DATE_SUB(NOW(), INTERVAL 31 DAY))");
        update(stack, "INSERT INTO ticket_notification.d_notification_delivery "
                + "(id, notification_id, event_id, user_id, channel, recipient, title, content, status,"
                + " attempts, next_retry_at, last_error, sent_at, create_time, update_time) VALUES ("
                + oldCancelledDeliveryId + ", " + oldReadId + ", 'RETENTION-OLD-CANCELLED', 999999, 'EMAIL',"
                + " 'retention@test', '保留测试旧已取消', '正文', 3, 0, NOW(3), '用户已关闭渠道', NULL,"
                + " DATE_SUB(NOW(), INTERVAL 31 DAY), DATE_SUB(NOW(), INTERVAL 31 DAY))");
        update(stack, "INSERT INTO ticket_notification.d_notification_delivery "
                + "(id, notification_id, event_id, user_id, channel, recipient, title, content, status,"
                + " attempts, next_retry_at, last_error, sent_at, create_time, update_time) VALUES ("
                + currentSentDeliveryId + ", " + currentReadId + ", 'RETENTION-CURRENT-SENT', 999999, 'EMAIL',"
                + " 'retention@test', '保留测试当前已发送', '正文', 1, 1, NOW(3), NULL, NOW(3), NOW(), NOW())");
        update(stack, "INSERT INTO ticket_notification.d_notification_delivery "
                + "(id, notification_id, event_id, user_id, channel, recipient, title, content, status,"
                + " attempts, next_retry_at, last_error, sent_at, create_time, update_time) VALUES ("
                + oldFailedDeliveryId + ", " + oldReadId + ", 'RETENTION-OLD-FAILED', 999999, 'EMAIL',"
                + " 'retention@test', '保留测试旧失败', '正文', 2, 5, NOW(3), 'IT 失败', NULL,"
                + " DATE_SUB(NOW(), INTERVAL 31 DAY), DATE_SUB(NOW(), INTERVAL 31 DAY))");
        update(stack, "INSERT INTO ticket_notification.d_notification_delivery "
                + "(id, notification_id, event_id, user_id, channel, recipient, title, content, status,"
                + " attempts, next_retry_at, last_error, sent_at, create_time, update_time) VALUES ("
                + oldPendingDeliveryId + ", " + oldReadId + ", 'RETENTION-OLD-PENDING', 999999, 'EMAIL',"
                + " 'retention@test', '保留测试旧待投递', '正文', 0, 0, '2099-01-01 00:00:00', NULL, NULL,"
                + " DATE_SUB(NOW(), INTERVAL 31 DAY), DATE_SUB(NOW(), INTERVAL 31 DAY))");

        update(stack, "INSERT INTO ticket_notification.d_notification_dead_letter "
                + "(id, event_id, event_type, order_number, user_id, message_json, error_message, attempts,"
                + " status, replay_count, last_replayed_at, create_time, update_time) VALUES ("
                + oldDeadLetterId + ", 'RETENTION-OLD-DEAD-REPLAYED', 'TICKET_ISSUED', 'RETENTION-ORD-OLD',"
                + " 999999, '{}', '保留测试旧已重放', 3, 1, 1, DATE_SUB(NOW(3), INTERVAL 31 DAY),"
                + " DATE_SUB(NOW(), INTERVAL 31 DAY), DATE_SUB(NOW(), INTERVAL 31 DAY))");
        update(stack, "INSERT INTO ticket_notification.d_notification_dead_letter "
                + "(id, event_id, event_type, order_number, user_id, message_json, error_message, attempts,"
                + " status, replay_count, last_replayed_at, create_time, update_time) VALUES ("
                + currentDeadLetterId + ", 'RETENTION-CURRENT-DEAD-REPLAYED', 'TICKET_ISSUED',"
                + " 'RETENTION-ORD-CURRENT', 999999, '{}', '保留测试当前已重放', 3, 1, 1, NOW(3), NOW(), NOW())");
        update(stack, "INSERT INTO ticket_notification.d_notification_dead_letter "
                + "(id, event_id, event_type, order_number, user_id, message_json, error_message, attempts,"
                + " status, replay_count, last_replayed_at, create_time, update_time) VALUES ("
                + oldPendingDeadLetterId + ", 'RETENTION-OLD-DEAD-PENDING', 'TICKET_ISSUED',"
                + " 'RETENTION-ORD-PENDING', 999999, '{}', '保留测试旧待处理', 3, 0, 0, NULL,"
                + " DATE_SUB(NOW(), INTERVAL 31 DAY), DATE_SUB(NOW(), INTERVAL 31 DAY))");

        update(stack, "INSERT INTO ticket_notification.d_notification_audit "
                + "(id, operator_id, action, target_type, target_id, result, before_state, after_state,"
                + " detail, create_time) VALUES (" + oldAuditId + ", 1, 'DEAD_LETTER_REPLAY', 'DEAD_LETTER',"
                + " 'RETENTION-OLD-AUDIT', 'SUCCESS', 'PENDING', 'REPLAYED', '保留测试旧审计',"
                + " DATE_SUB(NOW(), INTERVAL 181 DAY))");
        update(stack, "INSERT INTO ticket_notification.d_notification_audit "
                + "(id, operator_id, action, target_type, target_id, result, before_state, after_state,"
                + " detail, create_time) VALUES (" + currentAuditId + ", 1, 'DEAD_LETTER_REPLAY', 'DEAD_LETTER',"
                + " 'RETENTION-CURRENT-AUDIT', 'SUCCESS', 'PENDING', 'REPLAYED', '保留测试当前审计', NOW())");

        update(stack, "INSERT INTO ticket_order_0.d_trade_notification_outbox "
                + "(id, event_id, event_type, user_id, order_number, message_json, status, attempts,"
                + " next_retry_at, create_time, sent_at) VALUES (" + oldOutboxId
                + ", 'RETENTION-OLD-OUTBOX-SENT', 'TICKET_ISSUED', 999999, 'RETENTION-OLD-OUTBOX-SENT', '{}',"
                + " 1, 1, NOW(3), DATE_SUB(NOW(3), INTERVAL 31 DAY), DATE_SUB(NOW(3), INTERVAL 31 DAY))");
        update(stack, "INSERT INTO ticket_order_0.d_trade_notification_outbox "
                + "(id, event_id, event_type, user_id, order_number, message_json, status, attempts,"
                + " next_retry_at, create_time, sent_at) VALUES (" + currentOutboxId
                + ", 'RETENTION-CURRENT-OUTBOX-SENT', 'TICKET_ISSUED', 999999,"
                + " 'RETENTION-CURRENT-OUTBOX-SENT', '{}', 1, 1, NOW(3), NOW(3), NOW(3))");
        update(stack, "INSERT INTO ticket_order_0.d_trade_notification_outbox "
                + "(id, event_id, event_type, user_id, order_number, message_json, status, attempts,"
                + " next_retry_at, create_time, sent_at) VALUES (" + oldPendingOutboxId
                + ", 'RETENTION-OLD-OUTBOX-PENDING', 'TICKET_ISSUED', 999999,"
                + " 'RETENTION-OLD-OUTBOX-PENDING', '{}', 0, 0, '2099-01-01 00:00:00',"
                + " DATE_SUB(NOW(3), INTERVAL 31 DAY), NULL)");

        assertThat(stack.get("gateway", "/api/notification/admin/retention/preview", buyer.token()).status()).
                isEqualTo(403);
        assertThat(stack.get("gateway", "/api/ticket/admin/notification-outbox/retention/preview",
                buyer.token()).status()).isEqualTo(403);

        JsonNode notificationPreview = stack.get("gateway",
                "/api/notification/admin/retention/preview", admin).data();
        assertThat(notificationPreview.path("readNotificationDays").asInt()).isEqualTo(90);
        assertThat(notificationPreview.path("deliveryDays").asInt()).isEqualTo(30);
        assertThat(notificationPreview.path("replayedDeadLetterDays").asInt()).isEqualTo(30);
        assertThat(notificationPreview.path("auditDays").asInt()).isEqualTo(180);
        assertThat(notificationPreview.path("readNotifications").asLong()).isEqualTo(1);
        assertThat(notificationPreview.path("sentDeliveries").asLong()).isEqualTo(1);
        assertThat(notificationPreview.path("cancelledDeliveries").asLong()).isEqualTo(1);
        assertThat(notificationPreview.path("replayedDeadLetters").asLong()).isEqualTo(1);
        assertThat(notificationPreview.path("audits").asLong()).isEqualTo(1);
        JsonNode outboxPreview = stack.get("gateway",
                "/api/ticket/admin/notification-outbox/retention/preview", admin).data();
        assertThat(outboxPreview.path("sentDays").asInt()).isEqualTo(30);
        assertThat(outboxPreview.path("sentEvents").asLong()).isEqualTo(1);

        JsonNode notificationCleanup = stack.post("gateway",
                "/api/notification/admin/retention/cleanup", admin, Map.of()).data();
        assertThat(notificationCleanup.path("deletedReadNotifications").asLong()).isEqualTo(1);
        assertThat(notificationCleanup.path("deletedSentDeliveries").asLong()).isEqualTo(1);
        assertThat(notificationCleanup.path("deletedCancelledDeliveries").asLong()).isEqualTo(1);
        assertThat(notificationCleanup.path("deletedReplayedDeadLetters").asLong()).isEqualTo(1);
        assertThat(notificationCleanup.path("deletedAudits").asLong()).isEqualTo(1);
        JsonNode outboxCleanup = stack.post("gateway",
                "/api/ticket/admin/notification-outbox/retention/cleanup", admin, Map.of()).data();
        assertThat(outboxCleanup.path("deletedSentEvents").asLong()).isEqualTo(1);

        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification WHERE id IN ("
                + oldReadId + ")")).isEqualTo("0");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification WHERE id IN ("
                + currentReadId + "," + unreadId + ")")).isEqualTo("2");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification_delivery"
                + " WHERE id IN (" + oldSentDeliveryId + "," + oldCancelledDeliveryId + ")")).isEqualTo("0");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification_delivery"
                + " WHERE id IN (" + currentSentDeliveryId + "," + oldFailedDeliveryId + ","
                + oldPendingDeliveryId + ")")).isEqualTo("3");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification_dead_letter"
                + " WHERE id=" + oldDeadLetterId)).isEqualTo("0");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification_dead_letter"
                + " WHERE id IN (" + currentDeadLetterId + "," + oldPendingDeadLetterId + ")")).
                isEqualTo("2");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification_audit WHERE id="
                + oldAuditId)).isEqualTo("0");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_notification.d_notification_audit WHERE id="
                + currentAuditId)).isEqualTo("1");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_order_0.d_trade_notification_outbox WHERE id="
                + oldOutboxId)).isEqualTo("0");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_order_0.d_trade_notification_outbox WHERE id IN ("
                + currentOutboxId + "," + oldPendingOutboxId + ")")).isEqualTo("2");

        JsonNode notificationAfter = stack.get("gateway",
                "/api/notification/admin/retention/preview", admin).data();
        assertThat(notificationAfter.path("readNotifications").asLong()).isZero();
        assertThat(notificationAfter.path("sentDeliveries").asLong()).isZero();
        assertThat(notificationAfter.path("cancelledDeliveries").asLong()).isZero();
        assertThat(notificationAfter.path("replayedDeadLetters").asLong()).isZero();
        assertThat(notificationAfter.path("audits").asLong()).isZero();
        assertThat(stack.get("gateway", "/api/ticket/admin/notification-outbox/retention/preview", admin).
                data().path("sentEvents").asLong()).isZero();
    }

    private void verifyPaidNotificationValidation(TicketStack stack, String order) throws Exception {
        var caller = new ServiceIdentity("ticket-pay-service",
                stack.identities().resolve("private/ticket-pay-service.key").toString(), "");
        for (Map<String, ?> payload : List.of(
                Map.of("orderNumber", order, "payAmount", 1, "payTime", "2026-01-01T12:00:00"),
                Map.of("orderNumber", order + "1", "payAmount", 680, "payTime", "2026-01-01T12:00:00"))) {
            var request = stack.request("trade", "/internal/orders/" + order + "/paid", null).
                    header("X-Service-Token", caller.tokenFor("ticket-trade-service")).
                    header("Content-Type", "application/json").
                    POST(HttpRequest.BodyPublishers.ofString(stack.json.writeValueAsString(payload)));
            assertThat(stack.send(request).json().path("code").asInt()).isEqualTo(40900);
        }
    }

    private void verifyServiceIdentity(TicketStack stack) throws Exception {
        String route = "/internal/programs/1001";
        assertThat(stack.get("program", route, null).status()).isEqualTo(403);
        var caller = new ServiceIdentity("ticket-integration",
                stack.identities().resolve("private/ticket-integration.key").toString(), "");
        var key = Base64.getDecoder().decode(Files.readString(stack.identities().resolve("private/ticket-integration.key")));
        var privateKey = (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(key));
        var signer = Algorithm.RSA256(null, privateKey);
        Instant now = Instant.now();
        for (String invalid : List.of(caller.tokenFor("ticket-pay-service"),
                serviceToken(signer, "ticket-integration", now.minusSeconds(90), now.minusSeconds(30)),
                serviceToken(signer, "ticket-integration", now, now.plusSeconds(600)),
                serviceToken(signer, "ticket-trade-service", now, now.plusSeconds(60)))) {
            var request = stack.request("program", route, null).header("X-Service-Token", invalid).GET();
            assertThat(stack.send(request).status()).isEqualTo(403);
        }
        var signed = stack.request("program", route, null).
                header("X-Service-Token", caller.tokenFor("ticket-program-service")).GET();
        assertThat(stack.send(signed).data().path("id").asText()).isEqualTo("1001");
    }

    private String verifySessions(TicketStack stack) throws Exception {
        String email = "session@example.test";
        String original = "FirstTestPass123";
        String changed = "ChangedTestPass456";
        Map<String, String> login = Map.of("account", email, "password", original);
        String userId = stack.post("gateway", "/api/user/auth/register", null,
                Map.of("email", email, "password", original)).data().path("id").asText();
        String adminEmail = "monitor-admin@example.test";
        stack.post("gateway", "/api/user/auth/register", null,
                Map.of("email", adminEmail, "password", original)).data();
        update(stack, "UPDATE ticket_user.d_user SET role = 'ADMIN' WHERE email = 'monitor-admin@example.test'");
        String admin = token(stack, Map.of("account", adminEmail, "password", original));

        String first = token(stack, login);
        String second = token(stack, login);
        assertThat(first).isNotEqualTo(second);
        assertThat(stack.get("gateway", "/api/user/me", first).data().path("id").asText()).isEqualTo(userId);
        assertThat(stack.get("user", "/user/me", first).status()).isEqualTo(403);
        assertThat(stack.get("gateway", "/api-docs/user/v3/api-docs", null).status()).isEqualTo(200);
        assertThat(stack.get("gateway", "/api-docs/user/invalid", null).status()).isEqualTo(404);
        assertThat(stack.get("gateway", "/api/admin/monitor/summary", first).status()).isEqualTo(403);
        assertThat(stack.get("gateway", "/api/admin/monitor/summary", admin).status()).isEqualTo(200);
        assertThat(stack.sendRaw(stack.request("gateway", "/api/admin/monitor/index.html", admin).GET()).body()).
                contains("/api/admin/monitor/summary");
        assertThat(stack.get("admin", "/admin/monitor/summary", admin).status()).isEqualTo(403);
        verifyMonitorFailover(stack, admin);

        stack.post("gateway", "/api/user/auth/logout", first, Map.of()).data();
        assertThat(stack.get("gateway", "/api/user/me", first).status()).isEqualTo(401);
        stack.get("gateway", "/api/user/me", second).data();

        var preflight = stack.sendRaw(stack.request("gateway", "/api/user/auth/browser-login", null).
                header("Origin", "http://localhost:5173").
                header("Access-Control-Request-Method", "POST").
                method("OPTIONS", HttpRequest.BodyPublishers.noBody()));
        assertThat(preflight.statusCode()).isEqualTo(200);
        assertThat(preflight.headers().firstValue("Access-Control-Allow-Origin")).hasValue("http://localhost:5173");
        assertThat(preflight.headers().firstValue("Access-Control-Allow-Credentials")).hasValue("true");
        String browserLogin = "/api/user/auth/browser-login";
        assertThat(stack.post("gateway", browserLogin, null, login).status()).isEqualTo(403);
        var response = stack.sendRaw(stack.request("gateway", browserLogin, null).
                header("Origin", "http://localhost:5173").
                header("Content-Type", "application/json").
                POST(HttpRequest.BodyPublishers.ofString(stack.json.writeValueAsString(login))));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(stack.json.readTree(response.body()).path("data").has("token")).isFalse();
        String setCookie = response.headers().firstValue("Set-Cookie").orElseThrow();
        assertThat(setCookie).contains("HttpOnly", "SameSite=Lax", "Path=/api");
        String cookie = setCookie.split(";", 2)[0];
        assertThat(stack.send(stack.request("gateway", "/api/user/me", null).header("Cookie", cookie).GET()).status()).
                isEqualTo(200);
        var stream = stack.sendRaw(stack.request("gateway", "/api/agent/chat", null).
                header("Cookie", cookie).
                header("Origin", "http://localhost:5173").
                header("Content-Type", "application/json").
                header("Accept", "text/event-stream").
                POST(HttpRequest.BodyPublishers.ofString("{\"type\":\"assistant\",\"message\":\"请问如何查看订单？\"}")));
        assertThat(stream.statusCode()).isEqualTo(200);
        assertThat(stream.headers().firstValue("Content-Type").orElse("")).contains("text/event-stream");
        assertThat(stream.body()).contains("event:message", "event:done").doesNotContain("登录已过期");
        assertThat(stack.send(stack.request("gateway", "/api/user/auth/logout", null).
                header("Cookie", cookie).
                POST(HttpRequest.BodyPublishers.noBody())).status()).isEqualTo(403);
        String statusPath = "/api/user/admin/users/" + userId + "/status";
        assertThat(put(stack, statusPath, second, Map.of("enabled", false)).status()).isEqualTo(403);
        put(stack, "/api/user/me/password", second, Map.of("oldPassword", original, "newPassword", changed)).data();
        assertThat(stack.get("gateway", "/api/user/me", second).status()).isEqualTo(401);
        assertThat(stack.send(stack.request("gateway", "/api/user/me", null).header("Cookie", cookie).GET()).status()).
                isEqualTo(401);
        String active = token(stack, Map.of("account", email, "password", changed));
        put(stack, statusPath, admin, Map.of("enabled", false)).data();
        assertThat(stack.get("gateway", "/api/user/me", active).status()).isEqualTo(401);
        assertThat(stack.post("gateway", "/api/user/auth/login", null, Map.of("account", email, "password", changed)).
                json().path("code").asInt()).isEqualTo(40103);
        put(stack, statusPath, admin, Map.of("enabled", true)).data();
        assertThat(stack.get("gateway", "/api/user/me", active).status()).isEqualTo(401);
        assertThat(stack.redis.execInContainer("redis-cli", "CLIENT", "PAUSE", "5500", "ALL").getExitCode()).isZero();
        assertThat(stack.get("gateway", "/api/user/me", admin).status()).isEqualTo(503);
        assertThat(stack.redis.execInContainer("redis-cli", "CLIENT", "UNPAUSE").getExitCode()).isZero();
        assertThat(stack.get("gateway", "/api/user/me", admin).status()).isEqualTo(200);
        return admin;
    }

    private void verifyMonitorFailover(TicketStack stack, String admin) throws Exception {
        stack.fixtureDown.set(true);
        TicketStack.await("告警投递失败后重试", Duration.ofSeconds(15), () -> stack.webhookDeliveries.get() == 1);
        assertThat(stack.webhookAttempts.get()).isEqualTo(2);
        TicketStack.await("已确认下线告警", Duration.ofSeconds(5), () -> {
            try {
                return stack.redis.execInContainer("redis-cli", "LLEN", "ticket:monitor:{alerts}:pending").
                        getStdout().trim().equals("0");
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        });
        stack.stop("admin-peer");
        stack.fixtureDown.set(false);
        TicketStack.await("剩余监控实例推送恢复事件", Duration.ofSeconds(15), () -> stack.webhookDeliveries.get() == 2);
        var alerts = stack.get("gateway", "/api/admin/monitor/alerts", admin).data();
        assertThat(alerts).hasSize(2);
        assertThat(alerts.get(0).path("type").asText()).isEqualTo("RECOVERY");
        assertThat(alerts.get(1).path("type").asText()).isEqualTo("DOWN");
    }

    private void verifyIpLimit(TicketStack stack) throws Exception {
        var keys = stack.redis.execInContainer("redis-cli", "--scan", "--pattern", "ticket:gateway:limit:auth:*");
        for (String key : keys.getStdout().lines().filter(line -> !line.isBlank()).toList()) {
            stack.redis.execInContainer("redis-cli", "DEL", key);
        }
        for (int attempt = 0; attempt < 10; attempt++) {
            String loginPath = attempt % 2 == 0 ? "/api/user/auth/login" : "/api/user/auth/browser-login";
            var request = stack.request("gateway", loginPath, null).
                    header("Origin", "http://localhost:5173").
                    header("Content-Type", "application/json").
                    POST(HttpRequest.BodyPublishers.ofString("{}"));
            assertThat(stack.send(request).status()).isEqualTo(400);
        }
        assertThat(stack.get("gateway", "/api/user/auth/captcha", null).status()).isEqualTo(429);
    }

    private TicketStack.HttpResult put(TicketStack stack, String path, String token, Map<String, ?> body) throws Exception {
        return stack.send(stack.request("gateway", path, token).
                header("Content-Type", "application/json").
                PUT(HttpRequest.BodyPublishers.ofString(stack.json.writeValueAsString(body))));
    }

    private String token(TicketStack stack, Map<String, String> login) throws Exception {
        return stack.post("gateway", "/api/user/auth/login", null, login).data().path("token").asText();
    }

    private String serviceToken(Algorithm signer, String issuer, Instant issuedAt, Instant expiresAt) {
        return JWT.create().withIssuer(issuer).withAudience("ticket-program-service").
                withIssuedAt(issuedAt).withExpiresAt(expiresAt).sign(signer);
    }

    static Buyer register(TicketStack stack, int index) throws Exception {
        return register(stack, index, "IT" + UUID.randomUUID().toString().substring(0, 8));
    }

    static Buyer register(TicketStack stack, int index, String idNumber) throws Exception {
        String email = "buyer" + index + "@example.test";
        String password = UUID.randomUUID().toString().substring(0, 16) + "a1";
        return register(stack, index, idNumber, email, password);
    }

    static Buyer register(TicketStack stack, int index, String idNumber, String email, String password) throws Exception {
        stack.post("gateway", "/api/user/auth/register", null, Map.of("email", email, "password", password)).data();
        String token = stack.post("gateway", "/api/user/auth/login", null, Map.of("account", email, "password", password)).
                data().path("token").asText();
        var ticket = stack.post("gateway", "/api/user/ticket-users", token, Map.of(
                "name", "Fixture " + index, "idType", 2, "idNumber", idNumber));
        return new Buyer(token, ticket.data().path("id").asText());
    }

    static String createAdmin(TicketStack stack, String email) throws Exception {
        String password = "AdminTestPass123";
        stack.post("gateway", "/api/user/auth/register", null,
                Map.of("email", email, "password", password)).data();
        update(stack, "UPDATE ticket_user.d_user SET role = 'ADMIN' WHERE email = '" + email + "'");
        return stack.post("gateway", "/api/user/auth/login", null,
                Map.of("account", email, "password", password)).data().path("token").asText();
    }

    private void awaitTrace(TicketStack stack, String traceId, Set<String> expected) throws Exception {
        assertThat(traceId).as("响应缺少 W3C traceId：%s", traceId).matches("[0-9a-f]{32}");
        Set<String> services = new HashSet<>();
        try {
            TicketStack.await("追踪 " + traceId + " 应包含 " + expected, Duration.ofSeconds(60), () -> {
                try {
                    JsonNode trace = stack.trace(traceId);
                    trace.path("processes").elements().forEachRemaining(process -> services.add(process.path("serviceName").asText()));
                    return services.containsAll(expected);
                } catch (IOException | InterruptedException e) {
                    // 轮询期间 Jaeger 暂不可达视为未就绪，等待下轮重试
                    return false;
                }
            });
        } catch (AssertionError e) {
            throw new AssertionError(e.getMessage() + "，已观测服务：" + services, e);
        }
    }

    private void awaitStatus(TicketStack stack, Buyer buyer, String order, int status) throws InterruptedException {
        TicketStack.await(order + " 状态 " + status, Duration.ofSeconds(35), () -> {
            try {
                return stack.get("gateway", orderPath(order), buyer.token()).data().path("status").asInt() == status;
            } catch (IOException | InterruptedException e) {
                // 轮询期间服务暂不可达视为未就绪，等待下轮重试
                return false;
            }
        });
    }

    private String orderPath(String order) {
        return "/api/order/orders/" + order;
    }

    private String stockSnapshot(TicketStack stack, String order, int type) throws SQLException {
        return scalar(stack, stockQuery(order, type));
    }

    private String stockQuery(String order, int type) {
        return "SELECT CONCAT((SELECT COUNT(*) FROM ticket_program.d_stock_log WHERE order_number='"
                + order + "' AND type=" + type + "),':',remain_stock,':',"
                + "(SELECT sell_status FROM ticket_program.d_seat WHERE id=11001))"
                + " FROM ticket_program.d_ticket_category WHERE id=2001";
    }

    static void update(TicketStack stack, String sql) throws SQLException {
        try (var connection = stack.database(); var statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    static void insertDeadLetter(TicketStack stack, long id, String eventId, String orderNumber,
                                 long userId, String messageJson) throws SQLException {
        insertDeadLetter(stack, id, eventId, orderNumber, userId, messageJson, 3);
    }

    static void insertDeadLetter(TicketStack stack, long id, String eventId, String orderNumber,
                                 long userId, String messageJson, int attempts) throws SQLException {
        try (var connection = stack.database();
             var statement = connection.prepareStatement("""
                     INSERT INTO ticket_notification.d_notification_dead_letter
                     (id, event_id, event_type, order_number, user_id, message_json, error_message,
                      attempts, status, replay_count, create_time, update_time)
                     VALUES (?, ?, 'TICKET_ISSUED', ?, ?, ?, 'IT 构造死信', ?, 0, 0, NOW(3), NOW(3))
                     """)) {
            statement.setLong(1, id);
            statement.setString(2, eventId);
            statement.setString(3, orderNumber);
            statement.setLong(4, userId);
            statement.setString(5, messageJson);
            statement.setInt(6, attempts);
            statement.executeUpdate();
        }
    }

    static void insertFailedDelivery(TicketStack stack, long id, long notificationId, String eventId, long userId)
            throws SQLException {
        try (var connection = stack.database();
             var statement = connection.prepareStatement("""
                     INSERT INTO ticket_notification.d_notification_delivery
                     (id, notification_id, event_id, user_id, channel, recipient, title, content,
                      status, attempts, next_retry_at, last_error, create_time)
                     VALUES (?, ?, ?, ?, 'EMAIL', ?, '模拟失败投递', 'IT 构造的失败投递', 2, 5, NOW(3),
                             'IT 模拟渠道错误', NOW())
                     """)) {
            statement.setLong(1, id);
            statement.setLong(2, notificationId);
            statement.setString(3, eventId);
            statement.setLong(4, userId);
            statement.setString(5, "user" + userId + "@mock.tickets.local");
            statement.executeUpdate();
        }
    }

    static void insertPendingDelivery(TicketStack stack, long id, long notificationId, String eventId, long userId,
                                      String channel) throws SQLException {
        try (var connection = stack.database();
             var statement = connection.prepareStatement("""
                     INSERT INTO ticket_notification.d_notification_delivery
                     (id, notification_id, event_id, user_id, channel, recipient, title, content,
                      status, attempts, next_retry_at, create_time)
                     VALUES (?, ?, ?, ?, ?, ?, '待取消投递', 'IT 构造的待取消投递', 0, 0, NOW(3), NOW())
                     """)) {
            statement.setLong(1, id);
            statement.setLong(2, notificationId);
            statement.setString(3, eventId);
            statement.setLong(4, userId);
            statement.setString(5, channel);
            statement.setString(6, "SMS".equals(channel) ? "+86-000-" + userId
                    : "user" + userId + "@mock.tickets.local");
            statement.executeUpdate();
        }
    }

    static String scalar(TicketStack stack, String sql) throws SQLException {
        try (var connection = stack.database(); var statement = connection.createStatement(); var rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : "";
        }
    }

    static void awaitRow(TicketStack stack, String expected, String sql) throws InterruptedException {
        TicketStack.await(sql, Duration.ofSeconds(30), () -> {
            try {
                return expected.equals(scalar(stack, sql));
            } catch (SQLException e) {
                // 轮询断言期间的数据库查询失败直接让测试失败，而不是静默吞掉
                throw new IllegalStateException(e);
            }
        });
    }

    record Buyer(String token, String ticketUserId) {
    }
}
