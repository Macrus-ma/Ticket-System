package com.ticket.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static com.ticket.integration.CommerceIT.createAdmin;
import static com.ticket.integration.CommerceIT.scalar;
import static com.ticket.integration.CommerceIT.update;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 渠道对账全栈测试：使用 Mock 渠道走逐笔查单降级，验证分片下的对账批次/差异表、
 * ADMIN 接口与“本地退款成功但渠道无单”的差异落库。真实支付宝账单下载由离线协议测试覆盖。
 */
class PayReconcileIT {

    @TempDir(cleanup = CleanupMode.ON_SUCCESS)
    Path work;

    @Test
    @DisplayName("管理员手动对账能将 Mock 渠道差异写入对账批次与差异表并返回")
    void reconcilesMockChannelAndPersistsFindings() throws Exception {
        try (TicketStack stack = new TicketStack(work)) {
            stack.start(true);
            String admin = createAdmin(stack, "pay-reconcile-it-admin@example.test");
            update(stack, """
                    INSERT INTO ticket_pay_0.d_pay_bill_0
                    (id,out_order_no,order_number,user_id,amount,channel,status,trade_number,pay_time,create_time)
                    VALUES (910001,'P0000','0000',1,100.00,'MOCK',3,'MOCK-IT', '2026-12-19 09:00:00', '2026-12-19 09:00:00')
                    """);
            update(stack, """
                    INSERT INTO ticket_pay_0.d_refund_bill_0
                    (id,out_order_no,pay_bill_id,order_number,refund_scene,amount,status,reason,create_time)
                    VALUES (920001,'R0000',910001,'0000',2,30.00,2,'IT 渠道无退款记录',
                            '2026-12-19 10:00:00')
                    """);

            var run = stack.post("gateway", "/api/pay/admin/reconcile", admin, Map.of(
                    "channel", "MOCK",
                    "from", "2026-12-19T00:00:00",
                    "to", "2026-12-20T00:00:00"));

            assertThat(run.status()).isEqualTo(200);
            assertThat(run.json().path("code").asInt()).isZero();
            var batch = run.data().path("batch");
            assertThat(batch.path("channel").asText()).isEqualTo("MOCK");
            assertThat(batch.path("source").asText()).isEqualTo("QUERY_ONLY");
            assertThat(batch.path("status").asText()).isEqualTo("SUCCESS");
            assertThat(batch.path("scannedPaymentCount").asInt()).isEqualTo(1);
            assertThat(batch.path("scannedRefundCount").asInt()).isEqualTo(1);
            assertThat(batch.path("findingCount").asInt()).isEqualTo(1);
            var finding = run.data().path("findings").get(0);
            assertThat(finding.path("findingType").asText()).
                    isEqualTo("LOCAL_REFUND_SUCCESS_CHANNEL_NOT_SUCCESS");
            assertThat(finding.path("bizNo").asText()).isEqualTo("R0000");
            String batchNo = batch.path("batchNo").asText();
            assertThat(scalar(stack, "SELECT COUNT(*) FROM ticket_pay_0.d_pay_channel_reconcile_finding"
                    + " WHERE batch_no='" + batchNo + "' AND finding_type='LOCAL_REFUND_SUCCESS_CHANNEL_NOT_SUCCESS'")).
                    isEqualTo("1");

            var batches = stack.get("gateway", "/api/pay/admin/reconcile/batches?limit=10", admin);
            assertThat(batches.status()).isEqualTo(200);
            assertThat(batches.json().path("data").toString()).contains(batchNo);
            var detail = stack.get("gateway", "/api/pay/admin/reconcile/batches/" + batchNo, admin);
            assertThat(detail.status()).isEqualTo(200);
            assertThat(detail.data().path("findings").get(0).path("bizNo").asText()).isEqualTo("R0000");
        }
    }
}
