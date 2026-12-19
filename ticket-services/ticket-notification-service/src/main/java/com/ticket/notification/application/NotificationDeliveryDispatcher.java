package com.ticket.notification.application;

import com.ticket.notification.application.support.NotificationChannelCircuitOpenException;
import com.ticket.notification.application.support.NotificationChannelRegistry;
import com.ticket.notification.application.support.NotificationChannelSender;
import com.ticket.notification.application.support.NotificationDeliveryRetryPolicy;
import com.ticket.notification.application.support.NotificationDeliverySettings;
import com.ticket.notification.application.support.NotificationMetrics;
import com.ticket.notification.domain.channel.NotificationChannelMessage;
import com.ticket.notification.domain.channel.NotificationPermanentChannelException;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 站外通知投递巡检：抢占到期任务、按并发度调用渠道、记录成功/失败并退避重试。
 * 发送失败不阻塞站内信；超过最大次数后进入 FAILED，等待管理端查看或人工重放。
 */
@Service
public class NotificationDeliveryDispatcher implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(NotificationDeliveryDispatcher.class);

    private static final int MAX_ERROR_LENGTH = 500;

    private final NotificationDeliveryRepository deliveries;
    private final NotificationChannelRegistry channels;
    private final NotificationMetrics metrics;
    private final NotificationPreferenceService preferences;
    private final NotificationChannelSender sender;
    private final NotificationRecipientResolver recipients;
    private final NotificationDeliveryRetryPolicy retryPolicy;
    private final NotificationDeliverySettings settings;
    private final ExecutorService workerExecutor;

    public NotificationDeliveryDispatcher(NotificationDeliveryRepository deliveries,
                                          NotificationChannelRegistry channels,
                                          NotificationMetrics metrics,
                                          NotificationPreferenceService preferences,
                                          NotificationDeliverySettings settings,
                                          NotificationChannelSender sender,
                                          NotificationRecipientResolver recipients) {
        this.deliveries = deliveries;
        this.channels = channels;
        this.metrics = metrics;
        this.preferences = preferences;
        this.sender = sender;
        this.settings = settings;
        this.recipients = recipients;
        this.retryPolicy = new NotificationDeliveryRetryPolicy(settings.baseBackoffMs(), settings.maxBackoffMs());
        this.workerExecutor = Executors.newFixedThreadPool(settings.concurrency(),
                Thread.ofPlatform().name("notification-delivery-", 0).daemon(true).factory());
    }

    public void dispatch() {
        LocalDateTime now = LocalDateTime.now();
        List<NotificationDelivery> due = deliveries.findDue(now, settings.batchSize());
        List<Future<?>> futures = new ArrayList<>(due.size());
        for (NotificationDelivery delivery : due) {
            futures.add(workerExecutor.submit(() -> dispatchOne(delivery)));
        }
        awaitAll(futures);
    }

    private void dispatchOne(NotificationDelivery delivery) {
        LocalDateTime now = LocalDateTime.now();
        String token = UUID.randomUUID().toString();
        if (!deliveries.claim(delivery.id(), token, now, now.plusSeconds(settings.claimSeconds()))) {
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
            sender.send(delivery.channel(), () -> {
                String recipient = resolveRecipient(delivery, token);
                channels.resolve(delivery.channel()).send(
                        new NotificationChannelMessage(
                                delivery.id(),
                                delivery.eventId(),
                                delivery.userId(),
                                delivery.channel(),
                                recipient,
                                delivery.title(),
                                delivery.content()));
            });
        } catch (NotificationPermanentChannelException e) {
            recordPermanentFailure(delivery, token, attempts, e);
            return;
        } catch (NotificationChannelCircuitOpenException e) {
            recordCircuitOpen(delivery, token, e);
            return;
        } catch (RuntimeException e) {
            recordFailure(delivery, token, attempts, e);
            return;
        }
        deliveries.markSent(delivery.id(), token, attempts, LocalDateTime.now());
        metrics.delivery(delivery.channel(), "sent");
    }

    private String resolveRecipient(NotificationDelivery delivery, String token) {
        if (!recipients.usesSmtpEmail(delivery.channel())) {
            return delivery.recipient();
        }
        String recipient = recipients.resolveEmailAtDispatch(delivery.userId());
        if (!recipient.equals(delivery.recipient())
                && !deliveries.updateRecipient(delivery.id(), token, recipient)) {
            throw new IllegalStateException("更新通知收件人快照失败，任务租约可能已失效");
        }
        return recipient;
    }

    private void recordPermanentFailure(NotificationDelivery delivery, String token, int attempts,
                                        NotificationPermanentChannelException error) {
        String errorMessage = errorMessage(error);
        deliveries.markFailed(delivery.id(), token, attempts, errorMessage);
        metrics.delivery(delivery.channel(), "failed");
        log.warn("站外通知投递永久失败 deliveryId={} channel={} eventId={} attempts={} reason={}",
                delivery.id(), delivery.channel(), delivery.eventId(), attempts, errorMessage);
    }

    private void recordCircuitOpen(NotificationDelivery delivery, String token,
                                   NotificationChannelCircuitOpenException error) {
        LocalDateTime nextRetryAt = LocalDateTime.now().plus(error.retryAfter());
        deliveries.markRetry(delivery.id(), token, delivery.attempts(), nextRetryAt, errorMessage(error));
        metrics.delivery(delivery.channel(), "circuit_open");
        log.warn("通知渠道熔断中，保留待投递 deliveryId={} channel={} eventId={} nextRetryAt={}",
                delivery.id(), delivery.channel(), delivery.eventId(), nextRetryAt);
    }

    private void recordFailure(NotificationDelivery delivery, String token, int attempts, RuntimeException e) {
        String error = errorMessage(e);
        if (attempts >= settings.maxAttempts()) {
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

    private void awaitAll(List<Future<?>> futures) {
        for (Future<?> future : futures) {
            try {
                future.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                futures.forEach(pending -> pending.cancel(true));
                throw new IllegalStateException("等待站外通知投递被中断", e);
            } catch (ExecutionException e) {
                log.error("站外通知投递任务异常", e.getCause());
            }
        }
    }

    private String errorMessage(RuntimeException e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return e.getClass().getSimpleName();
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }

    @PreDestroy
    @Override
    public void close() {
        workerExecutor.shutdownNow();
    }
}
