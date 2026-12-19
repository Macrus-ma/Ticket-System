package com.ticket.order.domain.reconcile;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.api.program.dto.StockLogDTO;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.ticket.order.domain.reconcile.ReconcileFindingType.AMOUNT_MISMATCH;
import static com.ticket.order.domain.reconcile.ReconcileFindingType.MISSING_DEDUCT;
import static com.ticket.order.domain.reconcile.ReconcileFindingType.MISSING_RELEASE;
import static com.ticket.order.domain.reconcile.ReconcileFindingType.PAY_BILL_MISSING;
import static com.ticket.order.domain.reconcile.ReconcileFindingType.PAY_STATUS_MISMATCH;
import static com.ticket.order.domain.reconcile.ReconcileSeverity.ERROR;
import static com.ticket.order.domain.reconcile.ReconcileSeverity.WARN;

/**
 * 三方对账判定器（纯逻辑，无 Spring / 数据库 / Feign 依赖）。
 * <p>
 * 判定规则（订单状态为视角）：
 * <ol>
 *     <li>待支付 / 已支付 / 已退款订单必须有 DEDUCT 流水，否则 MISSING_DEDUCT；</li>
 *     <li>已取消 / 已退款订单必须有 RELEASE 流水，否则 MISSING_RELEASE；</li>
 *     <li>已支付订单必须有支付单（PAY_BILL_MISSING），且支付单状态为已支付（PAY_STATUS_MISMATCH）；</li>
 *     <li>已退款订单必须能拿到退款证据（成功的退款单，或支付单已退款），否则 PAY_STATUS_MISMATCH；</li>
 *     <li>订单金额与支付单金额必须一致，否则 AMOUNT_MISMATCH；</li>
 *     <li>依赖服务不可用 / 状态无法解析时输出 UNKNOWN，绝不猜测结论。</li>
 * </ol>
 * 已取消订单额外检查「支付单是否仍为已支付」（钱收了但订单取消，必须退款）；
 * 待支付订单额外检查「支付单是否已支付/已退款」（钱收了但订单没推进）。
 * </p>
 * <p>
 * 本轮不处理反向丢单（有扣减流水但没有订单），见 ReconcileService 中的 TODO。
 * </p>
 */
public final class ReconcileClassifier {

    /**
     * 对一单做完整判定，返回按规则顺序排列的发现项（没有问题时返回空列表，不返回 null）。
     */
    public List<ReconcileFinding> classify(ReconcileSnapshot snapshot) {
        List<ReconcileFinding> findings = new ArrayList<>(4);
        if (snapshot == null) {
            return findings;
        }
        Optional<OrderStatus> status = resolveStatus(snapshot.orderStatus());
        if (status.isEmpty()) {
            findings.add(ReconcileFinding.unknown("订单状态缺失或无法解析，无法判定：" + snapshot.orderStatus()));
            return findings;
        }
        checkStockLogs(snapshot, status.get(), findings);
        checkPayment(snapshot, status.get(), findings);
        return findings;
    }

    private void checkStockLogs(ReconcileSnapshot snapshot, OrderStatus status, List<ReconcileFinding> findings) {
        if (!snapshot.stockLogsAvailable()) {
            findings.add(ReconcileFinding.unknown("库存流水查询失败，扣减/释放情况无法判定"));
            return;
        }
        boolean hasDeduct = hasLog(snapshot.stockLogs(), StockLogDTO.TYPE_DEDUCT);
        boolean hasRelease = hasLog(snapshot.stockLogs(), StockLogDTO.TYPE_RELEASE);
        if (requiresDeduct(status) && !hasDeduct) {
            findings.add(new ReconcileFinding(MISSING_DEDUCT, ERROR,
                    "订单状态=" + status.getDescription() + "，但库存侧没有扣减流水，存在超卖或漏扣风险"));
        }
        if (requiresRelease(status) && !hasRelease) {
            findings.add(new ReconcileFinding(MISSING_RELEASE, WARN,
                    "订单状态=" + status.getDescription() + "，但库存侧没有释放流水，库存可能被长期占用"));
        }
    }

    private void checkPayment(ReconcileSnapshot snapshot, OrderStatus status, List<ReconcileFinding> findings) {
        // 只有「钱必须已经到账」或「钱必须已经退回」的状态才强制要求支付单证据；
        // 待支付/已取消订单可以根本没有支付单，不能把“没有支付单”误判成异常。
        boolean paymentEvidenceRequired = status == OrderStatus.PAID || status == OrderStatus.REFUNDED
                || status == OrderStatus.PARTIALLY_REFUNDED;
        if (!snapshot.payBillAvailable()) {
            if (paymentEvidenceRequired) {
                findings.add(ReconcileFinding.unknown("支付单查询失败，无法核对支付状态与金额"));
            }
            return;
        }
        PayBillDTO payBill = snapshot.payBill();
        if (payBill == null) {
            if (paymentEvidenceRequired) {
                findings.add(new ReconcileFinding(PAY_BILL_MISSING, ERROR,
                        "订单状态=" + status.getDescription() + "，但支付侧查不到支付单"));
            }
            return;
        }
        checkAmount(snapshot, payBill, findings);
        switch (status) {
            case PAID -> checkPaidOrder(payBill, findings);
            case REFUNDED -> checkRefundedOrder(snapshot, payBill, findings);
            case PARTIALLY_REFUNDED -> checkPartiallyRefundedOrder(snapshot, payBill, findings);
            case CANCEL -> checkCancelledOrder(payBill, findings);
            case NO_PAY -> checkUnpaidOrder(payBill, findings);
            default -> {
                // 枚举已穷举，保留分支只为编译期兜底
            }
        }
    }

    private void checkAmount(ReconcileSnapshot snapshot, PayBillDTO payBill, List<ReconcileFinding> findings) {
        BigDecimal orderAmount = snapshot.totalAmount();
        BigDecimal payAmount = payBill.amount();
        if (orderAmount == null || payAmount == null) {
            return;
        }
        if (orderAmount.compareTo(payAmount) != 0) {
            findings.add(new ReconcileFinding(AMOUNT_MISMATCH, ERROR,
                    "订单金额=" + orderAmount + "，支付单金额=" + payAmount + "，两者不一致"));
        }
    }

    private void checkPaidOrder(PayBillDTO payBill, List<ReconcileFinding> findings) {
        if (!isPayStatus(payBill, PayStatus.PAID)) {
            findings.add(new ReconcileFinding(PAY_STATUS_MISMATCH, ERROR,
                    "订单状态=已支付，但支付单状态=" + describePayStatus(payBill.status())));
        }
    }

    private void checkRefundedOrder(ReconcileSnapshot snapshot, PayBillDTO payBill,
                                    List<ReconcileFinding> findings) {
        // 成功的退款单是「钱确实退回去了」的直接证据；支付单状态兜底（异步更新时可能暂时查不到退款单）
        boolean refundBillSuccess = snapshot.refundBillAvailable()
                && Optional.ofNullable(snapshot.refundBill()).
                        map(RefundBillDTO::status).
                        filter(status -> Integer.valueOf(RefundBillDTO.STATUS_SUCCESS).equals(status)).
                        isPresent();
        if (refundBillSuccess || isPayStatus(payBill, PayStatus.REFUNDED)) {
            return;
        }
        if (!snapshot.refundBillAvailable()) {
            // 退款单服务查询失败时，「支付单还没写退款」可能是异步未完成，不能直接判异常
            findings.add(ReconcileFinding.unknown("退款单查询失败，退款证据不完整，无法判定"));
            return;
        }
        findings.add(new ReconcileFinding(PAY_STATUS_MISMATCH, ERROR,
                "订单状态=已退款，但支付单状态=" + describePayStatus(payBill.status())
                        + " 且没有成功的退款单"));
    }

    /**
     * 部分退款由票务服务编排：支付单保持已支付（钱只退了一部分），必须能看到成功的票级退款单；
     * 整单是否全部退完由订单状态 4 表达，不在分类器里用金额猜测。
     */
    private void checkPartiallyRefundedOrder(ReconcileSnapshot snapshot, PayBillDTO payBill,
                                             List<ReconcileFinding> findings) {
        if (!isPayStatus(payBill, PayStatus.PAID)) {
            findings.add(new ReconcileFinding(PAY_STATUS_MISMATCH, ERROR,
                    "订单状态部分退款，但支付单状态=" + describePayStatus(payBill.status())));
            return;
        }
        if (!snapshot.refundBillAvailable()) {
            findings.add(ReconcileFinding.unknown("退款单查询失败，部分退款证据不完整，无法判定"));
            return;
        }
        boolean refundBillSuccess = Optional.ofNullable(snapshot.refundBill()).
                map(RefundBillDTO::status).
                filter(status -> Integer.valueOf(RefundBillDTO.STATUS_SUCCESS).equals(status)).
                isPresent();
        if (!refundBillSuccess) {
            findings.add(new ReconcileFinding(PAY_STATUS_MISMATCH, ERROR,
                    "订单状态部分退款，但支付侧找不到成功的退款单"));
        }
    }

    private void checkCancelledOrder(PayBillDTO payBill, List<ReconcileFinding> findings) {
        if (isPayStatus(payBill, PayStatus.PAID)) {
            findings.add(new ReconcileFinding(PAY_STATUS_MISMATCH, ERROR,
                    "订单状态=已取消，但支付单仍为已支付，需要确认是否发起退款"));
        }
    }

    private void checkUnpaidOrder(PayBillDTO payBill, List<ReconcileFinding> findings) {
        if (isPayStatus(payBill, PayStatus.PAID) || isPayStatus(payBill, PayStatus.REFUNDED)) {
            findings.add(new ReconcileFinding(PAY_STATUS_MISMATCH, ERROR,
                    "订单状态=待支付，但支付单状态=" + describePayStatus(payBill.status())));
        }
    }

    /** 支付单状态是否等于指定值；状态缺失视为不匹配，与手写判空链等价但集中在一处 */
    private boolean isPayStatus(PayBillDTO payBill, PayStatus expected) {
        return Integer.valueOf(expected.getCode()).equals(payBill.status());
    }

    /**
     * 待支付：钱没收，库存必须先扣住；
     * 已支付：钱收了，库存必须已扣；
     * 已退款：曾经支付成功，扣减流水一定存在过。
     * 已取消不要求扣减（可能从未扣成功，例如下单校验阶段失败）。
     */
    private boolean requiresDeduct(OrderStatus status) {
        return status == OrderStatus.NO_PAY || status == OrderStatus.PAID || status == OrderStatus.REFUNDED
                || status == OrderStatus.PARTIALLY_REFUNDED;
    }

    private boolean requiresRelease(OrderStatus status) {
        return status == OrderStatus.CANCEL || status == OrderStatus.REFUNDED
                || status == OrderStatus.PARTIALLY_REFUNDED;
    }

    private boolean hasLog(List<StockLogDTO> stockLogs, int type) {
        if (stockLogs == null || stockLogs.isEmpty()) {
            return false;
        }
        return stockLogs.stream().anyMatch(log -> Integer.valueOf(type).equals(log.type()));
    }

    private Optional<OrderStatus> resolveStatus(Integer code) {
        if (code == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(OrderStatus.of(code));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private String describePayStatus(Integer code) {
        if (code == null) {
            return "未知";
        }
        for (PayStatus status : PayStatus.values()) {
            if (status.getCode() == code) {
                return status.getDescription();
            }
        }
        return "未知(" + code + ")";
    }
}
