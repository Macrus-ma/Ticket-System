package com.ticket.ticket.application;

import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.ticket.domain.model.TicketRefund;
import com.ticket.ticket.domain.repository.TicketRefundRepository;
import com.ticket.ticket.infrastructure.config.TicketProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 出票失败补偿：支付成功超过阈值仍没有电子票时自动发起整单全额退款。
 * 复用支付服务现有的整单退款能力（按订单号幂等），成功后由支付通知回写订单并释放库存；
 * 这里再主动释放一次未支付的额度占位（幂等，抢在订单回写之前）。
 */
@Service
public class TicketIssueFailureRefundService {

    private static final Logger log = LoggerFactory.getLogger(TicketIssueFailureRefundService.class);
    private static final String REFUND_REASON = "出票超时自动退款";

    private final TicketRefundRepository refunds;
    private final PayClient payClient;
    private final TicketProperties properties;
    private final QuotaReservationService quotaReservationService;

    public TicketIssueFailureRefundService(TicketRefundRepository refunds, PayClient payClient,
                                           TicketProperties properties,
                                           QuotaReservationService quotaReservationService) {
        this.refunds = refunds;
        this.payClient = payClient;
        this.properties = properties;
        this.quotaReservationService = quotaReservationService;
    }

    /** 查找或创建出票失败自动退款申请；已存在时直接返回原记录 */
    public TicketRefund requestAutoRefund(OrderDTO order) {
        if (order == null || order.totalAmount() == null || order.totalAmount().signum() <= 0) {
            throw new IllegalArgumentException("订单金额不合法，无法自动退款 orderNumber=" + (order == null ? null : order.orderNumber()));
        }
        Optional<TicketRefund> existing = refunds.findByOrderNumberAndType(order.orderNumber(),
                TicketRefund.TYPE_ISSUE_FAILURE);
        if (existing.isPresent()) {
            return existing.get();
        }
        LocalDateTime now = LocalDateTime.now();
        TicketRefund refund = new TicketRefund(null, "AUTO-" + order.orderNumber(), TicketRefund.TYPE_ISSUE_FAILURE,
                null, "", order.orderNumber(), order.userId(), order.totalAmount(), BigDecimal.ZERO,
                order.totalAmount(), BigDecimal.ZERO, TicketRefund.STATUS_PROCESSING, REFUND_REASON, "", 0,
                now, null, now);
        refunds.insert(refund);
        return refunds.findByRefundNo(refund.refundNo()).orElse(refund);
    }

    /** 推进一条自动退款任务，失败按退避重试，超过上限标记失败等待人工处理 */
    public void process(TicketRefund refund) {
        if (refund == null || refund.status() != TicketRefund.STATUS_PROCESSING) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        try {
            RefundBillDTO bill = RemoteResults.requireSuccess(payClient.refund(
                    new RefundCommand(refund.orderNumber(), refund.refundAmount(), refund.reason())));
            if (bill != null && Integer.valueOf(RefundBillDTO.STATUS_SUCCESS).equals(bill.status())) {
                refunds.markSuccess(refund.id(), now);
                quotaReservationService.releaseHeld(refund.orderNumber());
                log.info("出票失败自动退款成功 orderNumber={} refundNo={}", refund.orderNumber(), refund.refundNo());
            } else if (bill != null && Integer.valueOf(RefundBillDTO.STATUS_FAILED).equals(bill.status())) {
                refunds.markFailed(refund.id(), "支付服务退款失败", now);
                log.error("出票失败自动退款被支付服务判定失败 orderNumber={} refundNo={}",
                        refund.orderNumber(), refund.refundNo());
            } else {
                // 支付平台处理中不消耗失败次数，稍后继续查询/确认同一笔退款
                refunds.markRetry(refund.id(), refund.retryCount() == null ? 0 : refund.retryCount(),
                        now.plusSeconds(10), "支付服务退款处理中");
            }
        } catch (RuntimeException e) {
            int retries = (refund.retryCount() == null ? 0 : refund.retryCount()) + 1;
            if (retries >= properties.getIssue().getRefundMaxRetries()) {
                refunds.markFailed(refund.id(), "自动退款重试 " + retries + " 次仍失败：" + e.getMessage(), now);
                log.error("出票失败自动退款最终失败，需人工处理 orderNumber={} refundNo={}",
                        refund.orderNumber(), refund.refundNo(), e);
            } else {
                long delaySeconds = Math.min(300L, 5L * retries);
                refunds.markRetry(refund.id(), retries, now.plusSeconds(delaySeconds), e.getMessage());
                log.warn("出票失败自动退款失败，{} 秒后重试 orderNumber={} retry={}",
                        delaySeconds, refund.orderNumber(), retries);
            }
        }
    }
}
