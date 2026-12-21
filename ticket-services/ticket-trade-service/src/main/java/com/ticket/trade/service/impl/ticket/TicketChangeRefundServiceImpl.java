package com.ticket.trade.service.impl.ticket;

import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.trade.dto.order.OrderChangeLedgerCommand;
import com.ticket.trade.entity.ticket.TicketChange;
import com.ticket.trade.repository.ticket.TicketChangeRepository;
import com.ticket.trade.service.order.OrderRefundService;
import com.ticket.trade.service.ticket.TicketChangeRefundService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class TicketChangeRefundServiceImpl implements TicketChangeRefundService {

    private static final Logger log = LoggerFactory.getLogger(TicketChangeRefundServiceImpl.class);
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private final TicketChangeRepository ticketChangeRepository;
    private final TicketChangePersistenceService ticketChangePersistenceService;
    private final PayClient payClient;
    private final OrderRefundService orderRefundService;

    /**
     * 推进退差子流程与迟到支付退款：改签状态已是成功/失败终态，
     * 这里只维护独立可重试的退款子流程，不改变改签结果。
     */
    @Override
    public void processRefund(TicketChange change) {
        if (change == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        if (change.getStatus() == TicketChange.STATUS_SUCCESS) {
            processChangeRefund(change, now);
            return;
        }
        if (change.getStatus() == TicketChange.STATUS_FAILED) {
            processLatePaymentRefund(change, now);
        }
    }

    private void processChangeRefund(TicketChange change, LocalDateTime now) {
        if (change.getPriceDiff() == null || change.getPriceDiff().signum() >= 0) {
            return;
        }
        if (change.getRefundStatus() == TicketChange.REFUND_STATUS_NONE) {
            initiateRefund(change, TicketChange.REFUND_PURPOSE_CHANGE_REFUND, now);
            change = ticketChangeRepository.reload(change);
        }
        if (change.getRefundStatus() == TicketChange.REFUND_STATUS_PROCESSING) {
            executeRefund(change, now);
        }
    }

    private void processLatePaymentRefund(TicketChange change, LocalDateTime now) {
        if (!StringUtils.hasText(change.getPayBillNo())) {
            return;
        }
        if (change.getRefundStatus() == TicketChange.REFUND_STATUS_NONE) {
            String payBillNo = change.getPayBillNo();
            var query = TicketChangeRemoteCall.invoke(() -> payClient.getByOutOrderNo(payBillNo));
            if (!query.succeeded()) {
                scheduleLateCheck(change, now);
                log.warn("查询迟到改签补款支付结果失败 changeNo={} payBillNo={}",
                        change.getChangeNo(), change.getPayBillNo(), query.error());
                return;
            }
            PayBillDTO bill = query.value();
            try {
                if (bill == null || !Integer.valueOf(PayStatus.PAID.getCode()).equals(bill.status())) {
                    scheduleLateCheck(change, now);
                    return;
                }
                initiateRefund(change, TicketChange.REFUND_PURPOSE_LATE_PAYMENT, now);
                change = ticketChangeRepository.reload(change);
            } catch (RuntimeException e) {
                scheduleLateCheck(change, now);
                log.warn("查询迟到改签补款支付结果失败 changeNo={} payBillNo={}",
                        change.getChangeNo(), change.getPayBillNo(), e);
                return;
            }
        }
        if (change.getRefundStatus() == TicketChange.REFUND_STATUS_PROCESSING) {
            executeRefund(change, now);
        }
    }

    private void scheduleLateCheck(TicketChange change, LocalDateTime now) {
        int nextRetries = TicketChangeRetryPolicy.next(change);
        ticketChangeRepository.scheduleLateCheck(change.getId(), nextRetries,
                now.plusSeconds(TicketChangeRetryPolicy.backoffSeconds(nextRetries)));
    }

    private void initiateRefund(TicketChange change, String purpose, LocalDateTime now) {
        String refundRequestNo = nextChangeRefundNo(change);
        int updated = ticketChangeRepository.markRefundInitiated(change.getId(), refundRequestNo, purpose, now);
        if (updated > 0) {
            log.info("已创建改签退款申请 changeNo={} refundRequestNo={} purpose={}",
                    change.getChangeNo(), refundRequestNo, purpose);
        }
    }

    private void executeRefund(TicketChange change, LocalDateTime now) {
        boolean changeRefund = TicketChange.REFUND_PURPOSE_CHANGE_REFUND.equals(change.getRefundPurpose());
        if (change.getPriceDiff() == null || change.getPriceDiff().signum() == 0) {
            failRefund(change, "改签退款金额不合法", ZERO, now);
            return;
        }
        BigDecimal amount = changeRefund ? change.getPriceDiff().abs() : change.getPriceDiff();
        if (amount.signum() <= 0) {
            failRefund(change, "改签退款金额不合法", BigDecimal.ZERO, now);
            return;
        }
        String reason = changeRefund ? "改签票档降级退还差价" : "改签补款超时后迟到支付自动退款";
        RefundCommand command = new RefundCommand(change.getOrderNumber(), amount, reason,
                change.getRefundRequestNo(), change.getRefundPurpose(), change.getChangeNo());
        var result = TicketChangeRemoteCall.invoke(() -> payClient.refund(command));
        if (!result.succeeded()) {
            markRefundRetry(change, "改签退款结果待确认：" + result.error().getMessage(), now);
            log.warn("改签退款结果待确认 changeNo={} refundRequestNo={}",
                    change.getChangeNo(), change.getRefundRequestNo(), result.error());
            return;
        }
        RefundBillDTO bill = result.value();
        if (bill == null) {
            markRefundRetry(change, "支付服务未返回退款单", now);
            return;
        }
        if (Integer.valueOf(RefundBillDTO.STATUS_SUCCESS).equals(bill.status())) {
            try {
                if (changeRefund) {
                    recordChangeRefund(change, amount, now);
                    ticketChangePersistenceService.completeChangeRefund(change);
                } else {
                    ticketChangePersistenceService.completeLateRefund(change, now);
                }
                log.info("改签退款成功 changeNo={} purpose={} refundRequestNo={} amount={}",
                        change.getChangeNo(), change.getRefundPurpose(), change.getRefundRequestNo(), amount);
            } catch (RuntimeException e) {
                markRefundRetry(change, "改签退款结果落库失败：" + e.getMessage(), now);
                log.warn("改签退款结果落库失败 changeNo={}", change.getChangeNo(), e);
            }
            return;
        }
        if (Integer.valueOf(RefundBillDTO.STATUS_FAILED).equals(bill.status())) {
            String failReason = StringUtils.hasText(bill.failReason())
                    ? bill.failReason() : "支付渠道退款失败";
            BigDecimal successAmount = bill.successAmount() == null ? ZERO : bill.successAmount();
            String detail = successAmount.signum() > 0
                    ? failReason + "（已成功退回 " + successAmount.toPlainString() + " 元，需人工核对）"
                    : failReason;
            failRefund(change, detail, successAmount, now);
            return;
        }
        ticketChangeRepository.markRefundRetry(change.getId(), TicketChangeRetryPolicy.current(change),
                now.plusSeconds(10), "支付服务退款处理中");
    }

    private void recordChangeRefund(TicketChange change, BigDecimal amount, LocalDateTime now) {
        orderRefundService.applyChangeRefund(new OrderChangeLedgerCommand(change.getOrderNumber(),
                change.getRefundRequestNo(), change.getTicketId(), change.getTicketCode(), amount, now));
    }

    private void failRefund(TicketChange change, String reason, BigDecimal successAmount, LocalDateTime now) {
        try {
            if (TicketChange.REFUND_PURPOSE_CHANGE_REFUND.equals(change.getRefundPurpose())) {
                if (successAmount.signum() > 0) {
                    recordChangeRefund(change, successAmount, now);
                }
                ticketChangePersistenceService.failChangeRefund(change, reason);
            } else if (ticketChangeRepository.markRefundFailed(change.getId(), reason) == 0) {
                log.debug("改签退款失败状态已被其他任务更新 changeNo={}", change.getChangeNo());
            }
            log.error("改签退款明确失败，不自动重复退款，需人工处理 changeNo={} purpose={} refundRequestNo={} reason={} successAmount={}",
                    change.getChangeNo(), change.getRefundPurpose(), change.getRefundRequestNo(), reason, successAmount);
        } catch (RuntimeException e) {
            markRefundRetry(change, "改签退款失败状态落库失败：" + e.getMessage(), now);
            log.error("改签退款失败状态落库失败 changeNo={}", change.getChangeNo(), e);
        }
    }

    private void markRefundRetry(TicketChange change, String reason, LocalDateTime now) {
        int retries = TicketChangeRetryPolicy.next(change);
        ticketChangeRepository.markRefundRetry(change.getId(), retries,
                now.plusSeconds(TicketChangeRetryPolicy.backoffSeconds(retries)), reason);
    }

    private String nextChangeRefundNo(TicketChange change) {
        String orderNumber = change.getOrderNumber();
        String gene = orderNumber.length() <= 4 ? orderNumber
                : orderNumber.substring(orderNumber.length() - 4);
        return "CHR" + change.getChangeNo() + "-" + gene;
    }
}
