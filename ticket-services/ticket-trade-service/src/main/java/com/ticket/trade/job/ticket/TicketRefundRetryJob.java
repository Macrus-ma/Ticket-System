package com.ticket.trade.job.ticket;

import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.repository.ticket.TicketRefundRepository;
import com.ticket.trade.service.impl.ticket.TicketIssueFailureRefundService;
import com.ticket.trade.service.ticket.TicketRefundService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 推进到期的退款任务。当前处理出票失败整单退款，票级退票在后续能力中复用同一任务表。
 */
@Component
@RequiredArgsConstructor
public class TicketRefundRetryJob {

    private static final Logger log = LoggerFactory.getLogger(TicketRefundRetryJob.class);
    private static final int BATCH_SIZE = 100;

    private final TicketRefundRepository ticketRefundRepository;
    private final TicketIssueFailureRefundService issueFailureRefundService;
    private final TicketRefundService ticketRefundService;

    @Scheduled(fixedDelayString = "${ticket.ticket.issue.refund-retry-interval-ms:10000}")
    public void retry() {
        RetryTaskSupport.scanAndProcess(log, "扫描退款任务失败，等待下一轮重试",
                () -> ticketRefundRepository.findDue(LocalDateTime.now(), BATCH_SIZE), "退款任务处理失败 refundNo={}",
                TicketRefund::getRefundNo, this::process);
    }

    private void process(TicketRefund refund) {
        if (refund.getRefundType() == TicketRefund.TYPE_ISSUE_FAILURE) {
            issueFailureRefundService.process(refund);
        } else if (refund.getRefundType() == TicketRefund.TYPE_TICKET) {
            ticketRefundService.process(refund);
        }
    }
}
