package com.ticket.notification.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.api.notification.event.NotificationMessaging;
import com.ticket.notification.application.NotificationConsumeService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 通知事件监听器。
 * <p>
 * 手动 ack：业务落库成功才确认；解析失败或消费异常拒绝且不重新入队，消息由 RabbitMQ 转入死信队列。
 * 重试与死信落库由后续容错层负责，这里只做最基础的确认边界。
 * </p>
 */
@Component
@RequiredArgsConstructor
public class NotificationEventListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationEventListener.class);

    private final ObjectMapper objectMapper;
    private final NotificationConsumeService consumeService;

    @RabbitListener(queues = NotificationMessaging.QUEUE)
    public void onMessage(Message message, Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) {
        NotificationEvent event = null;
        try {
            event = objectMapper.readValue(message.getBody(), NotificationEvent.class);
        } catch (IOException | RuntimeException e) {
            log.error("通知消息无法解析，转入死信队列", e);
            reject(channel, deliveryTag);
            return;
        }
        try {
            consumeService.consume(event);
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            log.error("通知消息消费失败，转入死信队列 eventId={}", event.eventId(), e);
            reject(channel, deliveryTag);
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
