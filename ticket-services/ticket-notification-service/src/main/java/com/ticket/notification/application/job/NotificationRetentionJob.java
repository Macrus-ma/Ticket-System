package com.ticket.notification.application.job;

import com.ticket.notification.application.NotificationRetentionCleanupResult;
import com.ticket.notification.application.NotificationRetentionService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 每日清理到期的通知历史数据；单次异常不终止后续调度。
 */
@Component
@RequiredArgsConstructor
public class NotificationRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(NotificationRetentionJob.class);

    private final NotificationRetentionService retentionService;

    @Scheduled(cron = "${ticket.notification.retention.cleanup-cron:0 30 3 * * ?}")
    public void cleanup() {
        try {
            NotificationRetentionCleanupResult result = retentionService.cleanup();
            log.info("通知数据保留清理完成 readNotifications={} sentDeliveries={} cancelledDeliveries={}"
                            + " replayedDeadLetters={} audits={}",
                    result.deletedReadNotifications(), result.deletedSentDeliveries(),
                    result.deletedCancelledDeliveries(), result.deletedReplayedDeadLetters(),
                    result.deletedAudits());
        } catch (RuntimeException e) {
            log.error("通知数据保留清理失败，等待下一轮调度", e);
        }
    }
}
