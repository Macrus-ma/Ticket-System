package com.ticket.trade.notification.application;

import com.ticket.trade.notification.domain.repository.NotificationOutboxRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 通知 Outbox 积压指标：待中继事件数和最老事件年龄，用于判断中继是否落后。
 */
@Component
public class NotificationOutboxBacklogMetrics {

    public NotificationOutboxBacklogMetrics(MeterRegistry registry, NotificationOutboxRepository outbox) {
        Gauge.builder("ticket.trade.notification.outbox.backlog", outbox, NotificationOutboxRepository::countPending)
                .description("待中继的通知 Outbox 事件数")
                .register(registry);
        Gauge.builder("ticket.trade.notification.outbox.oldest_pending_age_seconds", outbox,
                        NotificationOutboxBacklogMetrics::oldestPendingAgeSeconds)
                .description("最老待中继通知 Outbox 事件的等待秒数")
                .register(registry);
    }

    private static double oldestPendingAgeSeconds(NotificationOutboxRepository outbox) {
        LocalDateTime oldest = outbox.findOldestPendingCreateTime();
        if (oldest == null) {
            return 0D;
        }
        long millis = Duration.between(oldest, LocalDateTime.now()).toMillis();
        return Math.max(0D, millis / 1000D);
    }
}
