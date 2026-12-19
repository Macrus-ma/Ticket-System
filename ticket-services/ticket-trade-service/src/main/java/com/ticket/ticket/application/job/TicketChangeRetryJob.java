package com.ticket.ticket.application.job;

import com.ticket.ticket.application.TicketChangeService;
import com.ticket.ticket.domain.model.TicketChange;
import com.ticket.ticket.domain.repository.TicketChangeRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 推进到期的改签任务，保证“目标库存已扣、原库存未放”的中间状态最终完成或补偿。
 */
@Component
@RequiredArgsConstructor
public class TicketChangeRetryJob {

    private static final Logger log = LoggerFactory.getLogger(TicketChangeRetryJob.class);
    private static final int BATCH_SIZE = 100;

    private final TicketChangeRepository changes;
    private final TicketChangeService changeService;

    @Scheduled(fixedDelayString = "${ticket.ticket.issue.refund-retry-interval-ms:10000}")
    public void retry() {
        LocalDateTime now = LocalDateTime.now();
        List<TicketChange> due;
        try {
            due = changes.findDue(now, BATCH_SIZE);
        } catch (RuntimeException e) {
            log.error("扫描改签任务失败，等待下一轮重试", e);
            due = List.of();
        }
        for (TicketChange change : due) {
            try {
                changeService.process(change);
            } catch (RuntimeException e) {
                log.warn("改签任务处理失败 changeNo={}", change.changeNo(), e);
            }
        }
        List<TicketChange> pendingPay;
        try {
            pendingPay = changes.findPendingPay(now, BATCH_SIZE);
        } catch (RuntimeException e) {
            log.error("扫描改签待补款任务失败，等待下一轮重试", e);
            pendingPay = List.of();
        }
        for (TicketChange change : pendingPay) {
            try {
                changeService.pollPendingPay(change);
            } catch (RuntimeException e) {
                log.warn("改签待补款任务处理失败 changeNo={}", change.changeNo(), e);
            }
        }
        List<TicketChange> refundDue;
        try {
            refundDue = changes.findRefundDue(now, BATCH_SIZE);
        } catch (RuntimeException e) {
            log.error("扫描改签退款任务失败，等待下一轮重试", e);
            refundDue = List.of();
        }
        for (TicketChange change : refundDue) {
            try {
                changeService.processRefund(change);
            } catch (RuntimeException e) {
                log.warn("改签退款任务处理失败 changeNo={}", change.changeNo(), e);
            }
        }
    }
}
