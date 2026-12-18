package com.ticket.ticket.application.job;

import com.ticket.ticket.application.QuotaReservationService;
import com.ticket.ticket.domain.repository.QuotaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 回收未支付订单残留的额度预占。订单取消/超时会主动释放，这里兜底进程崩溃或调用丢失的情况。
 * 多实例并发跑也安全：状态条件更新只有一个实例能成功，计数只在该成功更新后扣减。
 */
@Component
public class QuotaExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(QuotaExpiryJob.class);
    private static final int BATCH_SIZE = 100;

    private final QuotaRepository quotaRepository;
    private final QuotaReservationService quotaReservationService;

    public QuotaExpiryJob(QuotaRepository quotaRepository, QuotaReservationService quotaReservationService) {
        this.quotaRepository = quotaRepository;
        this.quotaReservationService = quotaReservationService;
    }

    @Scheduled(fixedDelayString = "${ticket.ticket.quota.cleanup-interval-ms:30000}")
    public void cleanupExpiredHolds() {
        try {
            List<String> due = quotaRepository.findExpiredHeldOrderNumbers(LocalDateTime.now(), BATCH_SIZE);
            for (String orderNumber : due) {
                try {
                    quotaReservationService.releaseHeld(orderNumber);
                } catch (RuntimeException e) {
                    log.warn("回收过期额度占用失败，等待下一轮重试 orderNumber={}", orderNumber, e);
                }
            }
        } catch (RuntimeException e) {
            log.error("扫描过期额度占用失败，等待下一轮重试", e);
        }
    }
}
