package com.ticket.ticket.application.job;

import com.ticket.ticket.application.TicketIssueFailureRefundService;
import com.ticket.ticket.application.TicketRefundService;
import com.ticket.ticket.domain.model.TicketRefund;
import com.ticket.ticket.domain.repository.TicketRefundRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 推进到期的退款任务。当前处理出票失败整单退款，票级退票在后续能力中复用同一任务表。
 */
@Component
public class TicketRefundRetryJob {

    private static final Logger log = LoggerFactory.getLogger(TicketRefundRetryJob.class);
    private static final int BATCH_SIZE = 100;

    private final TicketRefundRepository refunds;
    private final TicketIssueFailureRefundService issueFailureRefundService;
    private final TicketRefundService ticketRefundService;

    public TicketRefundRetryJob(TicketRefundRepository refunds,
                                TicketIssueFailureRefundService issueFailureRefundService,
                                TicketRefundService ticketRefundService) {
        this.refunds = refunds;
        this.issueFailureRefundService = issueFailureRefundService;
        this.ticketRefundService = ticketRefundService;
    }

    @Scheduled(fixedDelayString = "${ticket.ticket.issue.refund-retry-interval-ms:10000}")
    public void retry() {
        List<TicketRefund> due;
        try {
            due = refunds.findDue(LocalDateTime.now(), BATCH_SIZE);
        } catch (RuntimeException e) {
            log.error("扫描退款任务失败，等待下一轮重试", e);
            return;
        }
        for (TicketRefund refund : due) {
            try {
                if (refund.refundType() == TicketRefund.TYPE_ISSUE_FAILURE) {
                    issueFailureRefundService.process(refund);
                } else if (refund.refundType() == TicketRefund.TYPE_TICKET) {
                    ticketRefundService.process(refund);
                }
            } catch (RuntimeException e) {
                log.warn("退款任务处理失败 refundNo={}", refund.refundNo(), e);
            }
        }
    }
}
