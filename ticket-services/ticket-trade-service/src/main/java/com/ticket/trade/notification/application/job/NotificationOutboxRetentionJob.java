package com.ticket.trade.notification.application.job;

import com.ticket.trade.notification.application.NotificationOutboxRetentionCleanupResult;
import com.ticket.trade.notification.application.NotificationOutboxRetentionService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 每日清理已中继且超过保留期的通知 Outbox 事件。
 */
@Component
@RequiredArgsConstructor
public class NotificationOutboxRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(NotificationOutboxRetentionJob.class);

    private final NotificationOutboxRetentionService retentionService;

    @Scheduled(cron = "${ticket.notification.outbox.retention.cleanup-cron:0 15 3 * * ?}")
    public void cleanup() {
        try {
            NotificationOutboxRetentionCleanupResult result = retentionService.cleanup();
            log.info("通知 Outbox 已中继事件清理完成 deletedSentEvents={}", result.deletedSentEvents());
        } catch (RuntimeException e) {
            log.error("通知 Outbox 已中继事件清理失败，等待下一轮调度", e);
        }
    }
}
