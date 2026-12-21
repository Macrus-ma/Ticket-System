package com.ticket.trade.job.ticket;

import com.ticket.trade.entity.ticket.TicketChange;
import com.ticket.trade.repository.ticket.TicketChangeRepository;
import com.ticket.trade.service.ticket.TicketChangePaymentService;
import com.ticket.trade.service.ticket.TicketChangeRefundService;
import com.ticket.trade.service.ticket.TicketChangeService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 推进到期的改签任务，保证“目标库存已扣、原库存未放”的中间状态最终完成或补偿。
 */
@Component
@RequiredArgsConstructor
public class TicketChangeRetryJob {

    private static final Logger log = LoggerFactory.getLogger(TicketChangeRetryJob.class);
    private static final int BATCH_SIZE = 100;

    private final TicketChangeRepository ticketChangeRepository;
    private final TicketChangeService changeService;
    private final TicketChangePaymentService ticketChangePaymentService;
    private final TicketChangeRefundService ticketChangeRefundService;

    @Scheduled(fixedDelayString = "${ticket.ticket.issue.refund-retry-interval-ms:10000}")
    public void retry() {
        LocalDateTime now = LocalDateTime.now();
        RetryTaskSupport.scanAndProcess(log, "扫描改签任务失败，等待下一轮重试",
                () -> ticketChangeRepository.findDue(now, BATCH_SIZE), "改签任务处理失败 changeNo={}",
                TicketChange::getChangeNo, changeService::process);
        RetryTaskSupport.scanAndProcess(log, "扫描改签待补款任务失败，等待下一轮重试",
                () -> ticketChangeRepository.findPendingPay(now, BATCH_SIZE), "改签待补款任务处理失败 changeNo={}",
                TicketChange::getChangeNo, ticketChangePaymentService::pollPendingPay);
        RetryTaskSupport.scanAndProcess(log, "扫描改签退款任务失败，等待下一轮重试",
                () -> ticketChangeRepository.findRefundDue(now, BATCH_SIZE), "改签退款任务处理失败 changeNo={}",
                TicketChange::getChangeNo, ticketChangeRefundService::processRefund);
    }
}
