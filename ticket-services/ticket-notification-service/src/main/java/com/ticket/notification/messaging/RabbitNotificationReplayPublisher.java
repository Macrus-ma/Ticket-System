package com.ticket.notification.messaging;

import com.ticket.api.notification.event.NotificationMessaging;
import com.ticket.notification.port.NotificationReplayPublisher;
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
 * 死信重放发布器：把数据库中保存的原始消息重新发回主交换机和主队列。
 * 与生产端一样等待 publisher confirm，确保管理端点击重放时消息确实被 broker 收下。
 */
@Component
public class RabbitNotificationReplayPublisher implements NotificationReplayPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final long confirmTimeoutMs;

    public RabbitNotificationReplayPublisher(RabbitTemplate rabbitTemplate,
                                             @Value("${ticket.notification.replay.confirm-timeout-ms:5000}") long confirmTimeoutMs) {
        this.rabbitTemplate = rabbitTemplate;
        this.confirmTimeoutMs = Math.max(1L, confirmTimeoutMs);
    }

    @Override
    public void publish(String messageId, String messageJson) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding(StandardCharsets.UTF_8.name());
        properties.setMessageId(messageId);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        Message message = new Message(messageJson.getBytes(StandardCharsets.UTF_8), properties);
        CorrelationData correlation = new CorrelationData(messageId);
        rabbitTemplate.send(NotificationMessaging.EXCHANGE, NotificationMessaging.ROUTING_KEY, message, correlation);
        try {
            CorrelationData.Confirm confirm = correlation.getFuture().get(confirmTimeoutMs, TimeUnit.MILLISECONDS);
            if (confirm == null || !confirm.ack()) {
                throw new IllegalStateException("RabbitMQ 未确认重放消息 messageId=" + messageId);
            }
            // 无匹配队列时，交换机会先退回消息再发 ACK。
            if (correlation.getReturned() != null) {
                throw new IllegalStateException("通知未入队：" + correlation.getReturned().getReplyText());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待 RabbitMQ 重放确认被中断 messageId=" + messageId, e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("等待 RabbitMQ 重放确认失败 messageId=" + messageId, e);
        }
    }
}
