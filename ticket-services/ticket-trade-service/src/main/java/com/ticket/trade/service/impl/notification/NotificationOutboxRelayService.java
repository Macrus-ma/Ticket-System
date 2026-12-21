package com.ticket.trade.service.impl.notification;

import com.ticket.trade.entity.notification.NotificationOutboxEvent;
import com.ticket.trade.port.notification.NotificationEventPublisher;
import com.ticket.trade.repository.notification.NotificationOutboxRepository;
import com.ticket.trade.support.notification.NotificationOutboxRetryPolicy;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 通知发件箱巡检：抢占待投递事件、发布到 RabbitMQ、确认后标记已投递。
 * 发布确认超时或失败会保留待投递状态并按退避重试；重复投递由消费方 eventId 幂等兜底。
 */
@Service
public class NotificationOutboxRelayService {

    private static final Logger log = LoggerFactory.getLogger(NotificationOutboxRelayService.class);

    private static final int MAX_ERROR_LENGTH = 500;

    private final NotificationOutboxRepository notificationOutboxRepository;
    private final NotificationEventPublisher publisher;
    private final NotificationOutboxRetryPolicy retryPolicy;
    private final int batchSize;
    private final int claimSeconds;
    private final MeterRegistry meterRegistry;

    public NotificationOutboxRelayService(NotificationOutboxRepository notificationOutboxRepository,
                                          NotificationEventPublisher publisher,
                                          MeterRegistry meterRegistry,
                                          @Value("${ticket.notification.outbox.batch-size:100}") int batchSize,
                                          @Value("${ticket.notification.outbox.claim-seconds:30}") int claimSeconds,
                                          @Value("${ticket.notification.outbox.base-backoff-ms:2000}") long baseBackoffMs,
                                          @Value("${ticket.notification.outbox.max-backoff-ms:30000}") long maxBackoffMs) {
        this.notificationOutboxRepository = notificationOutboxRepository;
        this.publisher = publisher;
        this.meterRegistry = meterRegistry;
        this.retryPolicy = new NotificationOutboxRetryPolicy(baseBackoffMs, maxBackoffMs);
        this.batchSize = Math.max(1, batchSize);
        this.claimSeconds = Math.max(1, claimSeconds);
    }

    public void relay() {
        LocalDateTime now = LocalDateTime.now();
        List<NotificationOutboxEvent> due = notificationOutboxRepository.findDue(now, batchSize);
        for (NotificationOutboxEvent event : due) {
            relayOne(event);
        }
    }

    private void relayOne(NotificationOutboxEvent event) {
        LocalDateTime now = LocalDateTime.now();
        String token = UUID.randomUUID().toString();
        if (!notificationOutboxRepository.claim(event.getId(), token, now, now.plusSeconds(claimSeconds))) {
            return;
        }
        try {
            publisher.publish(event.getEventId(), event.getMessageJson());
            boolean saved = notificationOutboxRepository.markSent(event.getId(), token, LocalDateTime.now());
            countPublish(event, saved ? "success" : "claim_lost");
        } catch (RuntimeException e) {
            int failedAttempts = event.getAttempts() + 1;
            LocalDateTime nextRetryAt = retryPolicy.nextRetryAt(LocalDateTime.now(), failedAttempts);
            boolean saved = notificationOutboxRepository.markRetry(event.getId(), token, nextRetryAt, errorMessage(e));
            countPublish(event, saved ? "failed" : "claim_lost");
            log.warn("通知事件发布失败 eventId={} attempts={} retrySaved={}",
                    event.getEventId(), failedAttempts, saved, e);
        }
    }

    private void countPublish(NotificationOutboxEvent event, String outcome) {
        meterRegistry.counter("ticket.trade.notification.outbox.publish",
                "event_type", event.getEventType(), "outcome", outcome).increment();
    }

    private String errorMessage(RuntimeException e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return e.getClass().getSimpleName();
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}
