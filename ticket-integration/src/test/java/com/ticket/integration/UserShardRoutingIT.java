package com.ticket.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.ticket.integration.CommerceIT.*;
import static org.assertj.core.api.Assertions.assertThat;

class UserShardRoutingIT {

    private static final String ORDERS = "/api/order/orders";

    @TempDir
    Path work;

    @Test
    void existingAndNewAccountsKeepTheirOrderRoutes() throws Exception {
        // 发布回归可显式指定旧版；普通 CI 也始终执行重启前后订单、会话和分片校验。
        String baseline = System.getProperty("ticket.test.previousUserJar");
        Path previous = baseline == null ? null : TicketStack.ROOT.resolve(baseline);
        try (var stack = new TicketStack(work, previous)) {
            stack.start(true, false, Map.of());
            update(stack, "UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001");
            Buyer existing = register(stack, 100);
            var request = request(existing);
            String oldOrder = submit(stack, existing, request);

            stack.upgradeUserService();
            assertThat(submit(stack, existing, request)).isEqualTo(oldOrder);
            verifyAndCancel(stack, existing, oldOrder);

            var buckets = new HashSet<Integer>();
            for (int n = 0; n < 8; n++) {
                Buyer buyer = register(stack, n);
                var body = request(buyer);
                String order = submit(stack, buyer, body);
                assertThat(submit(stack, buyer, body)).isEqualTo(order);
                buckets.add(verifyAndCancel(stack, buyer, order));
            }
            assertThat(buckets).hasSize(8);
            verifyAndCancel(stack, existing, submit(stack, existing, request(existing)));
            assertThat(scalar(stack, "SELECT remain_stock FROM ticket_program.d_ticket_category WHERE id=2001")).
                    isEqualTo("1000");
        }
    }

    private Map<String, Object> request(Buyer buyer) {
        return Map.of("programId", "1001", "showTimeId", "3001", "categoryId", "2001", "quantity", 1,
                "ticketUserIds", List.of(buyer.ticketUserId()), "clientToken", UUID.randomUUID().toString(),
                "seatMode", "NONE");
    }

    private String submit(TicketStack stack, Buyer buyer, Map<String, Object> request) throws Exception {
        String number = stack.post("gateway", ORDERS, buyer.token(), request).data().path("orderNumber").asText();
        assertThat(number).matches("[0-9]+");
        return number;
    }

    private int verifyAndCancel(TicketStack stack, Buyer buyer, String order) throws Exception {
        long userId = Long.parseLong(scalar(stack, "SELECT user_id FROM ticket_user.d_ticket_user WHERE id=" +
                Long.parseLong(buyer.ticketUserId())));
        int bucket = (int) (userId % 8);
        String table = "ticket_order_" + bucket / 4 + ".d_order_" + bucket % 4;
        assertThat(scalar(stack, "SELECT COUNT(*) FROM " + table + " WHERE user_id=" + userId +
                " AND order_number='" + order + "'")).isEqualTo("1");
        assertThat(Long.parseLong(order.substring(order.length() - 4))).isEqualTo(userId % 10000);
        String path = ORDERS + "/" + order;
        assertThat(stack.get("gateway", path, buyer.token()).data().path("orderNumber").asText()).isEqualTo(order);
        var records = stack.get("gateway", ORDERS, buyer.token()).data().path("records");
        assertThat(records.findValuesAsText("orderNumber")).contains(order);
        stack.post("gateway", path + "/cancel", buyer.token(), Map.of()).data();
        awaitRow(stack, "1:1", "SELECT CONCAT(SUM(type=1),':',SUM(type=2)) FROM ticket_program.d_stock_log " +
                "WHERE order_number='" + order + "'");
        return bucket;
    }
}
