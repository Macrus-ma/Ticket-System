package com.ticket.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static com.ticket.integration.CommerceIT.awaitRow;
import static com.ticket.integration.CommerceIT.scalar;
import static com.ticket.integration.CommerceIT.update;

class ChangeSettlementIT {

    private static final String ORDERS = "/api/order/orders";

    @TempDir(cleanup = CleanupMode.ON_SUCCESS)
    Path work;

    @Test
    @DisplayName("改签差额结算：补款换票、退差子流程、超时撤销与迟到支付退款")
    void settleChangePriceDifference() throws Exception {
        try (TicketStack stack = new TicketStack(work)) {
            stack.start(true, false, Map.of("trade", List.of(
                    "--ticket.ticket.change.pay-timeout-seconds=3",
                    "--ticket.ticket.issue.refund-retry-interval-ms=1000")));
            String showTime = LocalDateTime.now().plusDays(14).withNano(0).
                    format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            update(stack, "UPDATE ticket_program.d_program_show_time SET show_time='" + showTime + "' WHERE id=3001");
            update(stack, "UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD('" + showTime
                    + "', INTERVAL 1 DAY) WHERE id=3002");

            verifySupplementChange(stack);
            verifyRefundChange(stack);
            verifyTimeoutAndLatePayment(stack);
        }
    }

    private void verifySupplementChange(TicketStack stack) throws Exception {
        CommerceIT.Buyer buyer = CommerceIT.register(stack, 11);
        String order = createPaidOrder(stack, buyer, 2001, 680);
        String ticketCode = awaitTicketCode(stack, order);
        String payShard = payShard(order);
        String gene = order.substring(order.length() - 4);

        var options = stack.get("gateway", "/api/ticket/tickets/" + ticketCode + "/change-options",
                buyer.token()).data();
        boolean hasTarget = false;
        for (var option : options) {
            if (option.path("categoryId").asLong() == 2002L) {
                hasTarget = true;
                assertThat(option.path("priceDiff").decimalValue()).isEqualByComparingTo("600");
            }
        }
        assertThat(hasTarget).isTrue();

        var change = stack.post("gateway", "/api/ticket/tickets/" + ticketCode + "/change", buyer.token(),
                Map.of("toShowTimeId", "3001", "toCategoryId", "2002", "channel", "MOCK")).data();
        assertThat(change.path("status").asInt()).isEqualTo(4);
        assertThat(change.path("priceDiff").decimalValue()).isEqualByComparingTo("600");
        String changeNo = change.path("changeNo").asText();
        String payBillNo = change.path("payBillNo").asText();
        assertThat(payBillNo).startsWith("PC").endsWith(gene);
        assertThat(change.path("payUrl").asText()).contains("mock://pay/");

        stack.post("gateway", "/api/pay/callback/mock", buyer.token(), Map.of(
                "outOrderNo", payBillNo, "amount", 600, "tradeNumber", "IT-CHG-" + changeNo)).data();
        awaitChangeStatus(stack, buyer, changeNo, 2);
        awaitRow(stack, "1280.00:2002:1", "SELECT CONCAT(price,':',category_id,':',change_count)"
                + " FROM ticket_order_0.d_ticket WHERE ticket_code='" + ticketCode + "'");
        awaitRow(stack, "600.00:3:0", "SELECT CONCAT(change_supplement_amount,':',status,':',refunded_ticket_count)"
                + " FROM " + orderTable(order) + " WHERE order_number='" + order + "'");
        assertThat(scalar(stack, "SELECT CONCAT(ledger_type,':',refund_amount) FROM " + ledgerTable(order)
                + " WHERE ticket_refund_no='" + changeNo + "'")).isEqualTo("CHANGE_SUPPLEMENT:600.00");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM " + payBillTable(order)
                + " WHERE order_number='" + order + "' AND biz_type='CHANGE_DIFF' AND biz_no='"
                + changeNo + "' AND status=3")).isEqualTo("1");
    }

    private void verifyRefundChange(TicketStack stack) throws Exception {
        CommerceIT.Buyer buyer = CommerceIT.register(stack, 12);
        String order = createPaidOrder(stack, buyer, 2002, 1280);
        String ticketCode = awaitTicketCode(stack, order);
        String payShard = payShard(order);

        var change = stack.post("gateway", "/api/ticket/tickets/" + ticketCode + "/change", buyer.token(),
                Map.of("toShowTimeId", "3001", "toCategoryId", "2001")).data();
        assertThat(change.path("status").asInt()).isEqualTo(2);
        assertThat(change.path("priceDiff").decimalValue()).isEqualByComparingTo("-600");
        String changeNo = change.path("changeNo").asText();
        awaitRow(stack, "2:2", "SELECT CONCAT(status,':',refund_status) FROM ticket_order_0.d_ticket_change"
                + " WHERE change_no='" + changeNo + "'");
        awaitRow(stack, "680.00:2001:1", "SELECT CONCAT(price,':',category_id,':',change_count)"
                + " FROM ticket_order_0.d_ticket WHERE ticket_code='" + ticketCode + "'");
        awaitRow(stack, "600.00:3:0:0.00", "SELECT CONCAT(change_refund_amount,':',status,':',refunded_ticket_count,':',"
                + "refunded_amount) FROM " + orderTable(order) + " WHERE order_number='" + order + "'");
        assertThat(scalar(stack, "SELECT CONCAT(ledger_type,':',refund_amount) FROM " + ledgerTable(order)
                + " WHERE ledger_type='CHANGE_REFUND' AND refund_amount=600.00")).isEqualTo("CHANGE_REFUND:600.00");
        assertThat(scalar(stack, "SELECT CONCAT(biz_type,':',status) FROM " + payShard
                + " WHERE order_number='" + order + "' AND biz_type='CHANGE_REFUND' AND amount=600.00")).
                isEqualTo("CHANGE_REFUND:2");
    }

    private void verifyTimeoutAndLatePayment(TicketStack stack) throws Exception {
        CommerceIT.Buyer buyer = CommerceIT.register(stack, 13);
        String order = createPaidOrder(stack, buyer, 2001, 680);
        String ticketCode = awaitTicketCode(stack, order);
        String payShard = payShard(order);

        var change = stack.post("gateway", "/api/ticket/tickets/" + ticketCode + "/change", buyer.token(),
                Map.of("toShowTimeId", "3001", "toCategoryId", "2002", "channel", "MOCK")).data();
        String changeNo = change.path("changeNo").asText();
        String payBillNo = change.path("payBillNo").asText();
        assertThat(change.path("status").asInt()).isEqualTo(4);

        awaitChangeStatus(stack, buyer, changeNo, 3);
        awaitRow(stack, "1:2001:680.00", "SELECT CONCAT(status,':',category_id,':',price)"
                + " FROM ticket_order_0.d_ticket WHERE ticket_code='" + ticketCode + "'");

        stack.post("gateway", "/api/pay/callback/mock", buyer.token(), Map.of(
                "outOrderNo", payBillNo, "amount", 600, "tradeNumber", "IT-LATE-" + changeNo)).data();
        awaitRow(stack, "3:2", "SELECT CONCAT(status,':',refund_status) FROM ticket_order_0.d_ticket_change"
                + " WHERE change_no='" + changeNo + "'");
        awaitRow(stack, "0.00:0.00:3", "SELECT CONCAT(change_supplement_amount,':',change_refund_amount,':',status)"
                + " FROM " + orderTable(order) + " WHERE order_number='" + order + "'");
        assertThat(scalar(stack, "SELECT CONCAT(biz_type,':',status) FROM " + payShard
                + " WHERE order_number='" + order + "' AND biz_type='LATE_PAYMENT' AND amount=600.00")).
                isEqualTo("LATE_PAYMENT:2");
        assertThat(scalar(stack, "SELECT COUNT(*) FROM " + ledgerTable(order)
                + " WHERE order_number='" + order + "' AND ledger_type IN ('CHANGE_SUPPLEMENT','CHANGE_REFUND')")).
                isEqualTo("0");
        assertThat(scalar(stack, "SELECT CONCAT(status,':',category_id,':',price) FROM ticket_order_0.d_ticket"
                + " WHERE ticket_code='" + ticketCode + "'")).isEqualTo("1:2001:680.00");
    }

    private void awaitChangeStatus(TicketStack stack, CommerceIT.Buyer buyer, String changeNo, int status)
            throws InterruptedException {
        TicketStack.await("改签状态 " + status + " " + changeNo, Duration.ofSeconds(35), () -> {
            try {
                return stack.get("gateway", "/api/ticket/changes/" + changeNo, buyer.token()).
                        data().path("status").asInt() == status;
            } catch (IOException | InterruptedException e) {
                return false;
            }
        });
    }

    private String createPaidOrder(TicketStack stack, CommerceIT.Buyer buyer, long categoryId, int amount)
            throws Exception {
        var created = stack.post("gateway", ORDERS, buyer.token(), Map.of(
                "programId", "1001", "showTimeId", "3001", "categoryId", String.valueOf(categoryId),
                "quantity", 1, "ticketUserIds", List.of(buyer.ticketUserId()),
                "clientToken", UUID.randomUUID().toString(), "seatMode", "NONE"));
        String order = created.data().path("orderNumber").asText();
        awaitRow(stack, "1", "SELECT COUNT(*) FROM " + orderTable(order) + " WHERE order_number='" + order + "'");
        var pay = stack.post("gateway", ORDERS + "/" + order + "/pay", buyer.token(), Map.of());
        String outOrderNo = pay.data().path("outOrderNo").asText();
        stack.post("gateway", "/api/pay/callback/mock", buyer.token(), Map.of(
                "outOrderNo", outOrderNo, "amount", amount, "tradeNumber", "IT-" + order)).data();
        TicketStack.await("订单支付成功 " + order, Duration.ofSeconds(35), () -> {
            try {
                return stack.get("gateway", ORDERS + "/" + order, buyer.token()).
                        data().path("status").asInt() == 3;
            } catch (IOException | InterruptedException e) {
                return false;
            }
        });
        return order;
    }

    private String awaitTicketCode(TicketStack stack, String order) throws Exception {
        awaitRow(stack, "1", "SELECT COUNT(*) FROM ticket_order_0.d_ticket WHERE order_number='" + order + "'");
        return scalar(stack, "SELECT ticket_code FROM ticket_order_0.d_ticket WHERE order_number='" + order + "'");
    }

    private String orderTable(String orderNumber) {
        int gene = Integer.parseInt(orderNumber.substring(orderNumber.length() - 4));
        return "ticket_order_" + (gene / 4 % 2) + ".d_order_" + (gene % 4);
    }

    private String ledgerTable(String orderNumber) {
        int gene = Integer.parseInt(orderNumber.substring(orderNumber.length() - 4));
        return "ticket_order_" + (gene / 4 % 2) + ".d_order_refund_ledger_" + (gene % 4);
    }

    private String payShard(String orderNumber) {
        int gene = Integer.parseInt(orderNumber.substring(orderNumber.length() - 4));
        return "ticket_pay_" + (gene / 2 % 2) + ".d_refund_bill_" + (gene % 2);
    }

    private String payBillTable(String orderNumber) {
        int gene = Integer.parseInt(orderNumber.substring(orderNumber.length() - 4));
        return "ticket_pay_" + (gene / 2 % 2) + ".d_pay_bill_" + (gene % 2);
    }
}
