package com.ticket.trade.messaging.notification;

import com.ticket.api.notification.event.NotificationMessaging;
import com.ticket.trade.port.notification.NotificationEventPublisher;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * RabbitMQ 通知发布器。等待 broker 的 publisher confirm 后再让发件箱标记已投递，
 * 避免本地以为发送成功而 broker 没有收下的静默丢失。
 */
@Component
public class RabbitNotificationEventPublisher implements NotificationEventPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final long confirmTimeoutMs;

    public RabbitNotificationEventPublisher(RabbitTemplate rabbitTemplate,
                                            @Value("${ticket.notification.outbox.confirm-timeout-ms:5000}") long confirmTimeoutMs) {
        this.rabbitTemplate = rabbitTemplate;
        this.confirmTimeoutMs = Math.max(1L, confirmTimeoutMs);
    }

    @Override
    public void publish(String eventId, String messageJson) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding(StandardCharsets.UTF_8.name());
        properties.setMessageId(eventId);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        Message message = new Message(messageJson.getBytes(StandardCharsets.UTF_8), properties);
        CorrelationData correlation = new CorrelationData(eventId);
        rabbitTemplate.send(NotificationMessaging.EXCHANGE, NotificationMessaging.ROUTING_KEY, message, correlation);
        try {
            CorrelationData.Confirm confirm = correlation.getFuture().get(confirmTimeoutMs, TimeUnit.MILLISECONDS);
            if (confirm == null || !confirm.ack()) {
                throw new IllegalStateException("RabbitMQ 未确认通知消息 eventId=" + eventId);
            }
            // 无匹配队列时，交换机会先退回消息再发 ACK。
            if (correlation.getReturned() != null) {
                throw new IllegalStateException("通知未入队：" + correlation.getReturned().getReplyText());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待 RabbitMQ 发布确认被中断 eventId=" + eventId, e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("等待 RabbitMQ 发布确认失败 eventId=" + eventId, e);
        }
    }
}
