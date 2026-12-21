package com.ticket.trade.job.ticket;

import com.ticket.trade.service.ticket.TicketOrderReconcileService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定时扫描近期已支付订单：补齐丢失的支付事件，并对超时未出票的订单发起自动退款。
 */
@Component
@RequiredArgsConstructor
public class PaidOrderTicketReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(PaidOrderTicketReconcileJob.class);

    private final TicketOrderReconcileService reconcileService;

    @Scheduled(fixedDelayString = "${ticket.ticket.issue.dispatch-interval-ms:500}")
    public void issuePending() {
        reconcileService.issuePending();
    }

    @Scheduled(fixedDelayString = "${ticket.ticket.issue.reconcile-interval-ms:60000}")
    public void reconcile() {
        try {
            reconcileService.reconcileRecent();
        } catch (RuntimeException e) {
            log.error("已支付订单补票任务执行失败，等待下一轮重试", e);
        }
    }
}
