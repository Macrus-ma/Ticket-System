package com.ticket.notification.application;

import com.ticket.notification.application.support.NotificationChannelRegistry;
import com.ticket.notification.application.support.NotificationDeliveryRetryPolicy;
import com.ticket.notification.application.support.NotificationMetrics;
import com.ticket.notification.domain.channel.NotificationChannelMessage;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 站外通知投递巡检：抢占到期任务、调用渠道 SPI、记录成功/失败并退避重试。
 * 发送失败不阻塞站内信；超过最大次数后进入 FAILED，等待管理端查看或人工重放。
 */
@Service
public class NotificationDeliveryDispatcher {

    private static final Logger log = LoggerFactory.getLogger(NotificationDeliveryDispatcher.class);

    private static final int MAX_ERROR_LENGTH = 500;

    private final NotificationDeliveryRepository deliveries;
    private final NotificationChannelRegistry channels;
    private final NotificationMetrics metrics;
    private final NotificationPreferenceService preferences;
    private final NotificationDeliveryRetryPolicy retryPolicy;
    private final int batchSize;
    private final int claimSeconds;
    private final int maxAttempts;

    public NotificationDeliveryDispatcher(NotificationDeliveryRepository deliveries,
                                          NotificationChannelRegistry channels,
                                          NotificationMetrics metrics,
                                          NotificationPreferenceService preferences,
                                          @Value("${ticket.notification.delivery.batch-size:100}") int batchSize,
                                          @Value("${ticket.notification.delivery.claim-seconds:30}") int claimSeconds,
                                          @Value("${ticket.notification.delivery.max-attempts:5}") int maxAttempts,
                                          @Value("${ticket.notification.delivery.base-backoff-ms:2000}") long baseBackoffMs,
                                          @Value("${ticket.notification.delivery.max-backoff-ms:30000}") long maxBackoffMs) {
        this.deliveries = deliveries;
        this.channels = channels;
        this.metrics = metrics;
        this.preferences = preferences;
        this.retryPolicy = new NotificationDeliveryRetryPolicy(baseBackoffMs, maxBackoffMs);
        this.batchSize = Math.max(1, batchSize);
        this.claimSeconds = Math.max(1, claimSeconds);
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    public void dispatch() {
        LocalDateTime now = LocalDateTime.now();
        List<NotificationDelivery> due = deliveries.findDue(now, batchSize);
        for (NotificationDelivery delivery : due) {
            dispatchOne(delivery, now);
        }
    }

    private void dispatchOne(NotificationDelivery delivery, LocalDateTime now) {
        String token = UUID.randomUUID().toString();
        if (!deliveries.claim(delivery.id(), token, now, now.plusSeconds(claimSeconds))) {
            return;
        }
        int attempts = delivery.attempts() + 1;
        try {
            if (!preferences.get(delivery.userId()).allows(delivery.channel())) {
                deliveries.markCancelled(delivery.id(), token, "用户已关闭渠道 " + delivery.channel());
                metrics.delivery(delivery.channel(), "cancelled");
                log.info("用户已关闭通知渠道，取消站外投递 deliveryId={} userId={} channel={}",
                        delivery.id(), delivery.userId(), delivery.channel());
                return;
            }
            channels.resolve(delivery.channel()).send(new NotificationChannelMessage(
                    delivery.id(),
                    delivery.eventId(),
                    delivery.userId(),
                    delivery.channel(),
                    delivery.recipient(),
                    delivery.title(),
                    delivery.content()));
        } catch (RuntimeException e) {
            recordFailure(delivery, token, attempts, e);
            return;
        }
        deliveries.markSent(delivery.id(), token, attempts, LocalDateTime.now());
        metrics.delivery(delivery.channel(), "sent");
    }

    private void recordFailure(NotificationDelivery delivery, String token, int attempts, RuntimeException e) {
        String error = errorMessage(e);
        if (attempts >= maxAttempts) {
            deliveries.markFailed(delivery.id(), token, attempts, error);
            metrics.delivery(delivery.channel(), "failed");
            log.error("站外通知投递最终失败 deliveryId={} channel={} eventId={} attempts={}",
                    delivery.id(), delivery.channel(), delivery.eventId(), attempts, e);
            return;
        }
        LocalDateTime nextRetryAt = retryPolicy.nextRetryAt(LocalDateTime.now(), attempts);
        deliveries.markRetry(delivery.id(), token, attempts, nextRetryAt, error);
        metrics.delivery(delivery.channel(), "retry");
        log.warn("站外通知投递失败，{} 后重试 deliveryId={} channel={} eventId={} attempts={}",
                nextRetryAt, delivery.id(), delivery.channel(), delivery.eventId(), attempts, e);
    }

    private String errorMessage(RuntimeException e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return e.getClass().getSimpleName();
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}
