package com.ticket.trade.service.impl.ticket;

import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.trade.config.ticket.TicketProperties;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.mapper.ticket.QuotaHolderMapper;
import com.ticket.trade.repository.ticket.TicketRefundRepository;
import com.ticket.trade.repository.ticket.TicketRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 出票失败补偿：支付成功超过阈值仍没有电子票时自动发起整单全额退款。
 * 复用支付服务现有的整单退款能力（按订单号幂等），成功后由支付通知回写订单并释放库存；
 * 这里再主动释放一次未支付的额度占位（幂等，抢在订单回写之前）。
 */
@Service
@RequiredArgsConstructor
public class TicketIssueFailureRefundService {

    private static final Logger log = LoggerFactory.getLogger(TicketIssueFailureRefundService.class);
    private static final String REFUND_REASON = "出票超时自动退款";

    private final TicketRefundRepository ticketRefundRepository;
    private final PayClient payClient;
    private final TicketProperties properties;
    private final TicketAutoRefundPersistenceService ticketAutoRefundPersistenceService;

    private final QuotaHolderMapper quotaHolderMapper;
    private final TicketRepository ticketRepository;

    /** 与出票使用相同的锁顺序。历史无占位订单仅允许补票，不在此处自动退款。 */
    @Transactional
    public Optional<TicketRefund> requestAutoRefund(Order order) {
        if (order == null || order.getTotalAmount() == null || order.getTotalAmount().signum() <= 0) {
            throw new IllegalArgumentException("订单金额不合法，无法自动退款 orderNumber=" + (order == null ? null : order.getOrderNumber()));
        }
        if (quotaHolderMapper.lockOrderHolders(order.getOrderNumber()).isEmpty()
                || ticketRepository.existsByOrderNumber(order.getOrderNumber())) {
            return Optional.empty();
        }
        Optional<TicketRefund> existing = ticketRefundRepository.findByOrderNumberAndType(order.getOrderNumber(),
                TicketRefund.TYPE_ISSUE_FAILURE);
        if (existing.isPresent()) {
            return existing;
        }
        TicketRefund refund = TicketRefund.builder().
                refundNo("AUTO-" + order.getOrderNumber()).
                refundType(TicketRefund.TYPE_ISSUE_FAILURE).
                orderNumber(order.getOrderNumber()).
                userId(order.getUserId()).
                paidAmount(order.getTotalAmount()).
                refundAmount(order.getTotalAmount()).
                status(TicketRefund.STATUS_PROCESSING).
                reason(REFUND_REASON).
                build();
        ticketRefundRepository.save(refund);
        return Optional.of(ticketRefundRepository.findByRefundNo(refund.getRefundNo()).orElse(refund));
    }

    /** 推进一条自动退款任务，失败按退避重试，超过上限标记失败等待人工处理 */
    public void process(TicketRefund refund) {
        if (refund == null || refund.getStatus() != TicketRefund.STATUS_PROCESSING) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        RefundBillDTO bill;
        try {
            bill = RemoteResults.requireSuccess(payClient.refund(
                    new RefundCommand(refund.getOrderNumber(), refund.getRefundAmount(), refund.getReason())));
        } catch (RuntimeException e) {
            handlePaymentFailure(refund, e, now);
            return;
        }
        if (bill != null && Integer.valueOf(RefundBillDTO.STATUS_SUCCESS).equals(bill.status())) {
            if (ticketAutoRefundPersistenceService.completeSuccess(refund, now)) {
                log.info("出票失败自动退款成功 orderNumber={} refundNo={}", refund.getOrderNumber(), refund.getRefundNo());
            }
        } else if (bill != null && Integer.valueOf(RefundBillDTO.STATUS_FAILED).equals(bill.status())) {
            if (ticketAutoRefundPersistenceService.completeFailure(refund, "支付服务退款失败", now)) {
                log.error("出票失败自动退款最终失败，需人工处理 orderNumber={} refundNo={}",
                        refund.getOrderNumber(), refund.getRefundNo());
            }
        } else {
            // 支付平台处理中不消耗失败次数，稍后继续查询/确认同一笔退款
            ticketRefundRepository.markRetry(refund.getId(), refund.getRetryCount() == null ? 0 : refund.getRetryCount(),
                    now.plusSeconds(10), "支付服务退款处理中");
        }
    }

    private void handlePaymentFailure(TicketRefund refund, RuntimeException e, LocalDateTime now) {
        int retries = (refund.getRetryCount() == null ? 0 : refund.getRetryCount()) + 1;
        if (retries >= properties.getIssue().getRefundMaxRetries()) {
            if (ticketAutoRefundPersistenceService.completeFailure(refund,
                    "自动退款重试 " + retries + " 次仍失败：" + e.getMessage(), now)) {
                log.error("出票失败自动退款最终失败，需人工处理 orderNumber={} refundNo={}",
                        refund.getOrderNumber(), refund.getRefundNo(), e);
            }
            return;
        }
        long delaySeconds = Math.min(300L, 5L * retries);
        ticketRefundRepository.markRetry(refund.getId(), retries, now.plusSeconds(delaySeconds), e.getMessage());
        log.warn("出票失败自动退款失败，{} 秒后重试 orderNumber={} retry={}",
                delaySeconds, refund.getOrderNumber(), retries);
    }
}
