package com.ticket.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.ticket.integration.CommerceIT.awaitRow;
import static com.ticket.integration.CommerceIT.scalar;
import static com.ticket.integration.CommerceIT.update;
import static org.assertj.core.api.Assertions.assertThat;

/** 单独通过 -Dit.test=BrowserPurchaseIT 运行，避免常规集成测试依赖 Node 和 Chromium。 */
class BrowserPurchaseIT {

    @Test
    void purchaseFromBrowserMatchesStoredOrderAndTicket(@TempDir Path work) throws Exception {
        try (TicketStack stack = new TicketStack(work)) {
            stack.startBrowserPurchase();
            update(stack, "UPDATE ticket_program.d_program SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=1001");
            update(stack, """
                    UPDATE ticket_program.d_program_show_time
                    SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001
                    """);
            update(stack, "UPDATE ticket_program.d_program_show_time SET status=0 WHERE id=3002");
            update(stack, """
                    INSERT INTO ticket_program.d_seat
                    (id,program_id,category_id,show_time_id,seat_no,row_no,col_no,area,price)
                    VALUES (11001,1001,2001,3001,'A-01',1,1,'Test',680)
                    """);

            String password = UUID.randomUUID().toString().substring(0, 16) + "a1";
            String email = "browser@example.test";
            String document = "IT" + UUID.randomUUID().toString().substring(0, 8);
            var buyer = CommerceIT.register(stack, 1, document, email, password);
            verifyBuyer(stack, buyer, document);
            Path receipt = work.resolve("receipt.json");
            runBrowser(stack.url("gateway"), email, password, receipt);
            var data = stack.json.readTree(receipt.toFile());
            String order = data.path("order").asText();
            String code = data.path("code").asText();
            assertThat(order).matches("[0-9]{4,64}");
            assertThat(code).matches("[A-Z0-9]{16}");
            verifyPurchase(stack, order, code);
        }
    }

    private void verifyBuyer(TicketStack stack, CommerceIT.Buyer buyer, String document) throws Exception {
        long id = Long.parseLong(buyer.ticketUserId());
        String fromBuyer = " FROM ticket_user.d_ticket_user WHERE id=" + id;
        String encrypted = scalar(stack, "SELECT id_number" + fromBuyer);
        String masked = document.substring(0, 3) + "***" + document.substring(6);
        assertThat(encrypted).isNotBlank().doesNotContain(document).isNotEqualTo(masked);
        assertThat(scalar(stack, "SELECT id_masked" + fromBuyer)).isEqualTo(masked);
        var profile = stack.get("gateway", "/api/user/ticket-users", buyer.token()).data();
        assertThat(profile.size()).isEqualTo(1);
        assertThat(profile.get(0).path("idMasked").asText()).isEqualTo(masked);
        assertThat(profile.toString()).doesNotContain(document, encrypted, "idNumber");
    }

    private void runBrowser(String gateway, String email, String password, Path receipt) throws Exception {
        Path log = receipt.resolveSibling("playwright.log");
        ProcessBuilder runner = new ProcessBuilder("node", "node_modules/@playwright/test/cli.js", "test").
                directory(TicketStack.ROOT.resolve("frontend").toFile()).
                redirectErrorStream(true).redirectOutput(log.toFile());
        runner.environment().put("TICKET_GATEWAY_URL", gateway);
        runner.environment().put("BROWSER_BUYER_EMAIL", email);
        runner.environment().put("BROWSER_BUYER_PASSWORD", password);
        runner.environment().put("BROWSER_RECEIPT", receipt.toString());
        Process playwright = runner.start();
        try {
            assertThat(playwright.waitFor(3, TimeUnit.MINUTES)).as("浏览器购票执行超时").isTrue();
            assertThat(playwright.exitValue()).as("Playwright 执行失败%n%s", Files.readString(log)).isZero();
        } finally {
            if (playwright.isAlive()) {
                playwright.descendants().forEach(ProcessHandle::destroyForcibly);
                playwright.destroyForcibly();
            }
        }
    }

    private void verifyPurchase(TicketStack stack, String order, String code) throws Exception {
        int gene = Integer.parseInt(order.substring(order.length() - 4));
        String orders = "ticket_order_" + (gene / 4 % 2) + ".d_order_" + (gene % 4);
        String bills = "ticket_pay_" + (gene / 2 % 2) + ".d_pay_bill_" + (gene % 2);
        String byOrder = " WHERE order_number='" + order + "'";
        awaitRow(stack, "3:680.00:1", "SELECT CONCAT(status,':',total_amount,':',issue_next_attempt_at IS NULL) FROM "
                + orders + byOrder);
        assertThat(scalar(stack, "SELECT COUNT(*) FROM " + bills + byOrder + " AND status=3 AND amount=680.00")).
                isEqualTo("1");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_order_0.d_ticket" + byOrder)).isEqualTo("1");
        assertThat(scalar(stack, "SELECT ticket_code FROM ticket_order_0.d_ticket" + byOrder
                + " AND seat_no='A-01' AND category_id=2001 AND status=1")).isEqualTo(code);
        assertThat(scalar(stack, "SELECT remain_stock FROM ticket_program.d_ticket_category WHERE id=2001")).
                isEqualTo("999");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_program.d_stock_log" + byOrder + " AND type=1")).
                isEqualTo("1");
        awaitRow(stack, "2", "SELECT sell_status FROM ticket_program.d_seat WHERE id=11001");
    }
}
