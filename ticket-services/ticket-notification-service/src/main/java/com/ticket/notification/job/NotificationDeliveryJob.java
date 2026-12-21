package com.ticket.notification.job;

import com.ticket.notification.service.impl.NotificationDeliveryDispatcher;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定时派发站外通知。调度任务吞掉本轮异常，避免一次数据库抖动取消后续投递。
 */
@Component
@RequiredArgsConstructor
public class NotificationDeliveryJob {

    private static final Logger log = LoggerFactory.getLogger(NotificationDeliveryJob.class);

    private final NotificationDeliveryDispatcher notificationDeliveryDispatcher;

    @Scheduled(fixedDelayString = "${ticket.notification.delivery.dispatch-interval-ms:1000}")
    public void dispatch() {
        try {
            notificationDeliveryDispatcher.dispatch();
        } catch (RuntimeException e) {
            log.error("站外通知投递巡检任务异常，等待下一轮重试", e);
        }
    }
}
