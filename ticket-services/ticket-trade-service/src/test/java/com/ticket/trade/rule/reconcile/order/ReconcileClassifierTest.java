package com.ticket.trade.rule.reconcile.order;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.api.program.dto.StockLogDTO;
import com.ticket.trade.enums.order.ReconcileFindingType;
import com.ticket.trade.enums.order.ReconcileSeverity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 三方对账判定器单元测试。
 * <p>
 * 分类器是纯函数（只吃 ReconcileSnapshot），不连数据库、不起 Spring 容器，
 * 因此这里覆盖 6 类 finding 的判定边界以及「依赖不可用 → UNKNOWN 而不是误判」的分支。
 * </p>
 */
class ReconcileClassifierTest {

    private static final String ORDER_NUMBER = "ORDER-20261209-0001";
    private static final BigDecimal ORDER_AMOUNT = new BigDecimal("100.00");

    private final ReconcileClassifier classifier = new ReconcileClassifier();

    // ---------- ① 缺扣减 ----------

    @Test
    @DisplayName("已支付订单缺少扣减流水 → MISSING_DEDUCT(ERROR)")
    void paidOrderWithoutDeductLogShouldReportMissingDeduct() {
        List<ReconcileFinding> findings = classify(OrderStatus.PAID,
                List.of(releaseLog()), true,
                paidBill("100.00"), true,
                null, false);

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.MISSING_DEDUCT);
        assertThat(findings.get(0).severity()).isEqualTo(ReconcileSeverity.ERROR);
        assertThat(findings.get(0).detail()).contains("没有扣减流水");
    }

    @Test
    @DisplayName("待支付订单缺少扣减流水 → MISSING_DEDUCT(ERROR)")
    void unpaidOrderWithoutDeductLogShouldReportMissingDeduct() {
        List<ReconcileFinding> findings = classify(OrderStatus.NO_PAY,
                List.of(), true,
                null, true,
                null, false);

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.MISSING_DEDUCT);
    }

    @Test
    @DisplayName("已取消订单不要求扣减流水（可能从未扣成功）")
    void cancelledOrderShouldNotRequireDeductLog() {
        List<ReconcileFinding> findings = classify(OrderStatus.CANCEL,
                List.of(releaseLog()), true,
                null, true,
                null, false);

        assertThat(findings).isEmpty();
    }

    // ---------- ② 缺释放 ----------

    @Test
    @DisplayName("已取消订单缺少释放流水 → MISSING_RELEASE(WARN)")
    void cancelledOrderWithoutReleaseLogShouldReportMissingRelease() {
        List<ReconcileFinding> findings = classify(OrderStatus.CANCEL,
                List.of(deductLog()), true,
                null, true,
                null, false);

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.MISSING_RELEASE);
        assertThat(findings.get(0).severity()).isEqualTo(ReconcileSeverity.WARN);
        assertThat(findings.get(0).detail()).contains("没有释放流水");
    }

    // ---------- ③ 支付单缺失 / 状态不一致 / 金额不一致 ----------

    @Test
    @DisplayName("已支付订单查不到支付单 → PAY_BILL_MISSING(ERROR)")
    void paidOrderWithoutPayBillShouldReportPayBillMissing() {
        List<ReconcileFinding> findings = classify(OrderStatus.PAID,
                List.of(deductLog()), true,
                null, true,
                null, false);

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.PAY_BILL_MISSING);
        assertThat(findings.get(0).severity()).isEqualTo(ReconcileSeverity.ERROR);
    }

    @Test
    @DisplayName("已支付订单但支付单仍待支付 → PAY_STATUS_MISMATCH(ERROR)")
    void paidOrderWithUnpaidPayBillShouldReportStatusMismatch() {
        List<ReconcileFinding> findings = classify(OrderStatus.PAID,
                List.of(deductLog()), true,
                bill(PayStatus.NO_PAY, "100.00"), true,
                null, false);

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.PAY_STATUS_MISMATCH);
        assertThat(findings.get(0).detail()).contains("支付单状态=待支付");
    }

    @Test
    @DisplayName("订单金额与支付单金额不一致 → AMOUNT_MISMATCH(ERROR)")
    void paidOrderWithDifferentAmountShouldReportAmountMismatch() {
        List<ReconcileFinding> findings = classify(OrderStatus.PAID,
                List.of(deductLog()), true,
                paidBill("99.99"), true,
                null, false);

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.AMOUNT_MISMATCH);
        assertThat(findings.get(0).severity()).isEqualTo(ReconcileSeverity.ERROR);
    }

    @Test
    @DisplayName("订单金额与支付单金额一致且状态正确 → 不产生 finding")
    void healthyPaidOrderShouldReportNothing() {
        List<ReconcileFinding> findings = classify(OrderStatus.PAID,
                List.of(deductLog()), true,
                paidBill("100.00"), true,
                null, false);

        assertThat(findings).isEmpty();
    }

    @Test
    @DisplayName("已取消订单的支付单仍是已支付 → PAY_STATUS_MISMATCH(ERROR)，提示需要退款")
    void cancelledOrderWithPaidBillShouldReportStatusMismatch() {
        List<ReconcileFinding> findings = classify(OrderStatus.CANCEL,
                List.of(deductLog(), releaseLog()), true,
                paidBill("100.00"), true,
                null, false);

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.PAY_STATUS_MISMATCH);
        assertThat(findings.get(0).detail()).contains("需要确认是否发起退款");
    }

    @Test
    @DisplayName("待支付订单的支付单已支付 → PAY_STATUS_MISMATCH(ERROR)")
    void unpaidOrderWithPaidBillShouldReportStatusMismatch() {
        List<ReconcileFinding> findings = classify(OrderStatus.NO_PAY,
                List.of(deductLog()), true,
                paidBill("100.00"), true,
                null, false);

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.PAY_STATUS_MISMATCH);
    }

    // ---------- ④ 已退款：退款证据 ----------

    @Test
    @DisplayName("已退款订单既没有退款单、支付单也还是已支付 → PAY_STATUS_MISMATCH(ERROR)")
    void refundedOrderWithoutRefundEvidenceShouldReportStatusMismatch() {
        List<ReconcileFinding> findings = classify(OrderStatus.REFUNDED,
                List.of(deductLog(), releaseLog()), true,
                paidBill("100.00"), true,
                null, true);

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.PAY_STATUS_MISMATCH);
        assertThat(findings.get(0).detail()).contains("没有成功的退款单");
    }

    @Test
    @DisplayName("已退款订单有成功的退款单 → 不产生 finding")
    void refundedOrderWithSuccessRefundBillShouldBeClean() {
        List<ReconcileFinding> findings = classify(OrderStatus.REFUNDED,
                List.of(deductLog(), releaseLog()), true,
                paidBill("100.00"), true,
                refundBill(RefundBillDTO.STATUS_SUCCESS), true);

        assertThat(findings).isEmpty();
    }

    @Test
    @DisplayName("已退款订单支付单已退款（退款单暂时查不到）→ 也算退款证据充分")
    void refundedOrderWithRefundedPayBillShouldBeClean() {
        List<ReconcileFinding> findings = classify(OrderStatus.REFUNDED,
                List.of(deductLog(), releaseLog()), true,
                bill(PayStatus.REFUNDED, "100.00"), true,
                null, false);

        assertThat(findings).isEmpty();
    }

    @Test
    @DisplayName("退款单查询失败且支付单未退款 → UNKNOWN，不能直接判异常")
    void refundBillQueryFailureShouldReportUnknown() {
        List<ReconcileFinding> findings = classify(OrderStatus.REFUNDED,
                List.of(deductLog(), releaseLog()), true,
                paidBill("100.00"), true,
                null, false);

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.UNKNOWN);
        assertThat(findings.get(0).severity()).isEqualTo(ReconcileSeverity.WARN);
    }

    // ---------- 依赖不可用 / 状态异常 → UNKNOWN ----------

    @Test
    @DisplayName("库存流水查询失败 → UNKNOWN，不误判为缺扣减")
    void stockLogQueryFailureShouldReportUnknown() {
        List<ReconcileFinding> findings = classify(OrderStatus.PAID,
                null, false,
                paidBill("100.00"), true,
                null, false);

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.UNKNOWN);
        assertThat(findings.get(0).detail()).contains("库存流水查询失败");
    }

    @Test
    @DisplayName("已支付订单支付单查询失败 → UNKNOWN，不误判为支付单缺失")
    void payBillQueryFailureShouldReportUnknown() {
        List<ReconcileFinding> findings = classify(OrderStatus.PAID,
                List.of(deductLog()), true,
                null, false,
                null, false);

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.UNKNOWN);
        assertThat(findings.get(0).detail()).contains("支付单查询失败");
    }

    @Test
    @DisplayName("订单状态缺失或非法 → UNKNOWN，不继续猜测后续规则")
    void unknownOrderStatusShouldReportUnknown() {
        List<ReconcileFinding> findings = classifier.classify(new ReconcileSnapshot(
                ORDER_NUMBER, 99, ORDER_AMOUNT, List.of(deductLog()), true,
                paidBill("100.00"), true, null, false));

        assertThat(findings).extracting(ReconcileFinding::type).
                containsExactly(ReconcileFindingType.UNKNOWN);
        assertThat(findings.get(0).detail()).contains("订单状态缺失或无法解析");
    }

    @Test
    @DisplayName("快照为 null 时返回空列表而不是抛异常")
    void nullSnapshotShouldReturnEmptyList() {
        assertThat(classifier.classify(null)).isEmpty();
    }

    // ---------- 测试构造器 ----------

    private List<ReconcileFinding> classify(OrderStatus status,
                                            List<StockLogDTO> stockLogs, boolean stockLogsAvailable,
                                            PayBillDTO payBill, boolean payBillAvailable,
                                            RefundBillDTO refundBill, boolean refundBillAvailable) {
        return classifier.classify(new ReconcileSnapshot(
                ORDER_NUMBER,
                status == null ? null : status.getCode(),
                ORDER_AMOUNT,
                stockLogs,
                stockLogsAvailable,
                payBill,
                payBillAvailable,
                refundBill,
                refundBillAvailable));
    }

    private StockLogDTO deductLog() {
        return new StockLogDTO(ORDER_NUMBER, 10L, 20L, 2, StockLogDTO.TYPE_DEDUCT, "NONE",
                LocalDateTime.of(2026, 12, 9, 9, 0));
    }

    private StockLogDTO releaseLog() {
        return new StockLogDTO(ORDER_NUMBER, 10L, 20L, 2, StockLogDTO.TYPE_RELEASE, "NONE",
                LocalDateTime.of(2026, 12, 9, 9, 5));
    }

    private PayBillDTO paidBill(String amount) {
        return bill(PayStatus.PAID, amount);
    }

    private PayBillDTO bill(PayStatus status, String amount) {
        return new PayBillDTO(1L, "P" + ORDER_NUMBER, ORDER_NUMBER, 7L, new BigDecimal(amount),
                "MOCK", status.getCode(), "TRADE-1",
                LocalDateTime.of(2026, 12, 9, 9, 1), LocalDateTime.of(2026, 12, 9, 9, 1), "");
    }

    private RefundBillDTO refundBill(int status) {
        return new RefundBillDTO(1L, "R" + ORDER_NUMBER, 1L, ORDER_AMOUNT, status,
                LocalDateTime.of(2026, 12, 9, 10, 0));
    }
}
