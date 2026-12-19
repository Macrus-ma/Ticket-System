package com.ticket.trade.notification.application.job;

import com.ticket.trade.notification.application.NotificationOutboxRelayService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定时重投通知发件箱。调度任务吞掉本轮异常，避免异常取消后续调度。
 */
@Component
@RequiredArgsConstructor
public class NotificationOutboxRelayJob {

    private static final Logger log = LoggerFactory.getLogger(NotificationOutboxRelayJob.class);

    private final NotificationOutboxRelayService relayService;

    @Scheduled(fixedDelayString = "${ticket.notification.outbox.relay-interval-ms:1000}")
    public void relay() {
        try {
            relayService.relay();
        } catch (RuntimeException e) {
            log.error("通知发件箱巡检任务异常，等待下一轮重试", e);
        }
    }
}
