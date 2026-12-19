package com.ticket.notification.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.api.notification.event.NotificationMessaging;
import com.ticket.notification.application.NotificationConsumeService;
import com.ticket.notification.application.NotificationDeadLetterService;
import com.ticket.notification.application.support.NotificationMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 通知事件监听器。
 * <p>
 * 手动 ack：消费成功确认；消费异常在监听器内做有限次数重试，耗尽后把原始消息与最后错误写入死信表，
 * 再确认原消息。只有死信落库失败时才退回 RabbitMQ 死信队列兜底，避免通知消息静默丢失。
 * </p>
 */
@Component
public class NotificationEventListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationEventListener.class);

    private final ObjectMapper objectMapper;
    private final NotificationConsumeService consumeService;
    private final NotificationDeadLetterService deadLetterService;
    private final NotificationMetrics metrics;
    private final int maxAttempts;
    private final long retryBackoffMs;

    public NotificationEventListener(ObjectMapper objectMapper,
                                     NotificationConsumeService consumeService,
                                     NotificationDeadLetterService deadLetterService,
                                     NotificationMetrics metrics,
                                     @Value("${ticket.notification.consumer.max-attempts:3}") int maxAttempts,
                                     @Value("${ticket.notification.consumer.retry-backoff-ms:300}") long retryBackoffMs) {
        this.objectMapper = objectMapper;
        this.consumeService = consumeService;
        this.deadLetterService = deadLetterService;
        this.metrics = metrics;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.retryBackoffMs = Math.max(0L, retryBackoffMs);
    }

    @RabbitListener(queues = NotificationMessaging.QUEUE)
    public void onMessage(Message message, Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) {
        NotificationEvent event;
        try {
            event = objectMapper.readValue(message.getBody(), NotificationEvent.class);
        } catch (IOException | RuntimeException e) {
            log.error("通知消息无法解析，记录死信", e);
            recordUnparseable(message, channel, deliveryTag, e);
            return;
        }
        if (event == null) {
            recordUnparseable(message, channel, deliveryTag, new IllegalArgumentException("通知消息为空"));
            return;
        }
        try {
            consumeWithRetry(event);
        } catch (RuntimeException e) {
            log.error("通知消息消费重试耗尽，记录死信 eventId={}", event.eventId(), e);
            if (recordDeadLetter(event, message, e)) {
                ack(channel, deliveryTag);
            } else {
                reject(channel, deliveryTag);
            }
            return;
        }
        ack(channel, deliveryTag);
    }

    private void consumeWithRetry(NotificationEvent event) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                consumeService.consume(event);
                return;
            } catch (RuntimeException e) {
                last = e;
                metrics.consumeFailed(event.type());
                if (attempt < maxAttempts) {
                    log.warn("通知消息消费失败，{}ms 后重试 eventId={} attempt={}/{}",
                            retryBackoffMs, event.eventId(), attempt, maxAttempts, e);
                    sleep(retryBackoffMs);
                }
            }
        }
        throw last == null ? new IllegalStateException("通知消息消费重试未执行 eventId=" + event.eventId()) : last;
    }

    private void recordUnparseable(Message message, Channel channel, long deliveryTag, Exception error) {
        try {
            deadLetterService.recordUnparseable(rawBody(message), errorMessage(error), 1);
            metrics.deadLetter("parse");
        } catch (RuntimeException recordError) {
            log.error("解析失败通知落死信库失败，退回 broker 死信队列", recordError);
            reject(channel, deliveryTag);
            return;
        }
        ack(channel, deliveryTag);
    }

    private boolean recordDeadLetter(NotificationEvent event, Message message, RuntimeException error) {
        try {
            deadLetterService.record(event, rawBody(message), errorMessage(error), maxAttempts);
            metrics.deadLetter("consume");
            return true;
        } catch (RuntimeException recordError) {
            log.error("通知消费失败落死信库失败，退回 broker 死信队列 eventId={}", event.eventId(), recordError);
            return false;
        }
    }

    private void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("通知消息消费重试被中断", e);
        }
    }

    private String rawBody(Message message) {
        return new String(message.getBody(), StandardCharsets.UTF_8);
    }

    private String errorMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    private void ack(Channel channel, long deliveryTag) {
        try {
            channel.basicAck(deliveryTag, false);
        } catch (IOException e) {
            log.warn("通知消息确认失败，等待 broker 重投 deliveryTag={}", deliveryTag, e);
        }
    }

    private void reject(Channel channel, long deliveryTag) {
        try {
            channel.basicNack(deliveryTag, false, false);
        } catch (IOException e) {
            // 通道已经断开时消息会由 RabbitMQ 重投，下一次消费仍会按同样逻辑处理
            log.warn("通知消息拒绝失败，等待 broker 重投 deliveryTag={}", deliveryTag, e);
        }
    }
}
