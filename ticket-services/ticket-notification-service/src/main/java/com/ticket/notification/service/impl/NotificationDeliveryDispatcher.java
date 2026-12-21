package com.ticket.notification.service.impl;

import com.ticket.notification.channel.NotificationChannelMessage;
import com.ticket.notification.channel.NotificationPermanentChannelException;
import com.ticket.notification.entity.NotificationDelivery;
import com.ticket.notification.repository.NotificationDeliveryRepository;
import com.ticket.notification.rule.NotificationPreferencePolicy;
import com.ticket.notification.service.NotificationPreferenceService;
import com.ticket.notification.support.NotificationChannelCircuitOpenException;
import com.ticket.notification.support.NotificationChannelRegistry;
import com.ticket.notification.support.NotificationChannelSender;
import com.ticket.notification.support.NotificationDeliveryRetryPolicy;
import com.ticket.notification.support.NotificationDeliverySettings;
import com.ticket.notification.support.NotificationMetrics;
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

    private final NotificationDeliveryRepository notificationDeliveryRepository;
    private final NotificationChannelRegistry notificationChannelRegistry;
    private final NotificationMetrics metrics;
    private final NotificationPreferenceService notificationPreferenceService;
    private final NotificationChannelSender sender;
    private final NotificationRecipientResolver recipients;
    private final NotificationDeliveryRetryPolicy retryPolicy;
    private final NotificationDeliverySettings settings;
    private final ExecutorService executorService;

    public NotificationDeliveryDispatcher(NotificationDeliveryRepository notificationDeliveryRepository,
                                          NotificationChannelRegistry notificationChannelRegistry,
                                          NotificationMetrics metrics,
                                          NotificationPreferenceService notificationPreferenceService,
                                          NotificationDeliverySettings settings,
                                          NotificationChannelSender sender,
                                          NotificationRecipientResolver recipients) {
        this.notificationDeliveryRepository = notificationDeliveryRepository;
        this.notificationChannelRegistry = notificationChannelRegistry;
        this.metrics = metrics;
        this.notificationPreferenceService = notificationPreferenceService;
        this.sender = sender;
        this.settings = settings;
        this.recipients = recipients;
        this.retryPolicy = new NotificationDeliveryRetryPolicy(settings.baseBackoffMs(), settings.maxBackoffMs());
        this.executorService = Executors.newFixedThreadPool(settings.concurrency(),
                Thread.ofPlatform().name("notification-delivery-", 0).daemon(true).factory());
    }

    public void dispatch() {
        LocalDateTime now = LocalDateTime.now();
        List<NotificationDelivery> due = notificationDeliveryRepository.findDue(now, settings.batchSize());
        List<Future<?>> futures = new ArrayList<>(due.size());
        for (NotificationDelivery delivery : due) {
            futures.add(executorService.submit(() -> dispatchOne(delivery)));
        }
        awaitAll(futures);
    }

    private void dispatchOne(NotificationDelivery delivery) {
        LocalDateTime now = LocalDateTime.now();
        String token = UUID.randomUUID().toString();
        if (!notificationDeliveryRepository.claim(delivery.getId(), token, now, now.plusSeconds(settings.claimSeconds()))) {
            return;
        }
        int attempts = delivery.getAttempts() + 1;
        try {
            if (!NotificationPreferencePolicy.allows(notificationPreferenceService.get(delivery.getUserId()), delivery.getChannel())) {
                notificationDeliveryRepository.markCancelled(delivery.getId(), token, "用户已关闭渠道 " + delivery.getChannel());
                metrics.delivery(delivery.getChannel(), "cancelled");
                log.info("用户已关闭通知渠道，取消站外投递 deliveryId={} userId={} channel={}",
                        delivery.getId(), delivery.getUserId(), delivery.getChannel());
                return;
            }
            sender.send(delivery.getChannel(), () -> {
                String recipient = resolveRecipient(delivery, token);
                notificationChannelRegistry.resolve(delivery.getChannel()).send(
                        new NotificationChannelMessage(
                                delivery.getId(),
                                delivery.getEventId(),
                                delivery.getUserId(),
                                delivery.getChannel(),
                                recipient,
                                delivery.getTitle(),
                                delivery.getContent()));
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
        notificationDeliveryRepository.markSent(delivery.getId(), token, attempts, LocalDateTime.now());
        metrics.delivery(delivery.getChannel(), "sent");
    }

    private String resolveRecipient(NotificationDelivery delivery, String token) {
        if (!recipients.usesSmtpEmail(delivery.getChannel())) {
            return delivery.getRecipient();
        }
        String recipient = recipients.resolveEmailAtDispatch(delivery.getUserId());
        if (!recipient.equals(delivery.getRecipient())
                && !notificationDeliveryRepository.updateRecipient(delivery.getId(), token, recipient)) {
            throw new IllegalStateException("更新通知收件人快照失败，任务租约可能已失效");
        }
        return recipient;
    }

    private void recordPermanentFailure(NotificationDelivery delivery, String token, int attempts,
                                        NotificationPermanentChannelException error) {
        String errorMessage = errorMessage(error);
        notificationDeliveryRepository.markFailed(delivery.getId(), token, attempts, errorMessage);
        metrics.delivery(delivery.getChannel(), "failed");
        log.warn("站外通知投递永久失败 deliveryId={} channel={} eventId={} attempts={} reason={}",
                delivery.getId(), delivery.getChannel(), delivery.getEventId(), attempts, errorMessage);
    }

    private void recordCircuitOpen(NotificationDelivery delivery, String token,
                                   NotificationChannelCircuitOpenException error) {
        LocalDateTime nextRetryAt = LocalDateTime.now().plus(error.retryAfter());
        notificationDeliveryRepository.markRetry(delivery.getId(), token, delivery.getAttempts(), nextRetryAt, errorMessage(error));
        metrics.delivery(delivery.getChannel(), "circuit_open");
        log.warn("通知渠道熔断中，保留待投递 deliveryId={} channel={} eventId={} nextRetryAt={}",
                delivery.getId(), delivery.getChannel(), delivery.getEventId(), nextRetryAt);
    }

    private void recordFailure(NotificationDelivery delivery, String token, int attempts, RuntimeException e) {
        String error = errorMessage(e);
        if (attempts >= settings.maxAttempts()) {
            notificationDeliveryRepository.markFailed(delivery.getId(), token, attempts, error);
            metrics.delivery(delivery.getChannel(), "failed");
            log.error("站外通知投递最终失败 deliveryId={} channel={} eventId={} attempts={}",
                    delivery.getId(), delivery.getChannel(), delivery.getEventId(), attempts, e);
            return;
        }
        LocalDateTime nextRetryAt = retryPolicy.nextRetryAt(LocalDateTime.now(), attempts);
        notificationDeliveryRepository.markRetry(delivery.getId(), token, attempts, nextRetryAt, error);
        metrics.delivery(delivery.getChannel(), "retry");
        log.warn("站外通知投递失败，{} 后重试 deliveryId={} channel={} eventId={} attempts={}",
                nextRetryAt, delivery.getId(), delivery.getChannel(), delivery.getEventId(), attempts, e);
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
        executorService.shutdownNow();
    }
}
