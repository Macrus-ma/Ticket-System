package com.ticket.order.infrastructure.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.order.application.event.OrderCreateEvent;
import com.ticket.order.application.port.OrderEventPublisher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Kafka 下单事件发布器（V4：只等 broker ack，不等落库）。
 * <p>
 * 消息 key 用订单号：同一订单的事件永远落同一个分区，消费者天然按订单串行；
 * 发送用 {@code get(timeout)} 同步等 ack，拿到 ack 才向客户端返回，避免"发出去了但 broker 没收到"。
 * </p>
 */
@Component
@ConditionalOnProperty(prefix = "ticket.order.async", name = "enabled", havingValue = "true", matchIfMissing = true)
public class KafkaOrderEventPublisher implements OrderEventPublisher {

    private static final long SEND_TIMEOUT_SECONDS = 3;

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final String topic;

    public KafkaOrderEventPublisher(KafkaTemplate<String, String> orderKafkaTemplate,
                                    ObjectMapper objectMapper,
                                    @Value("${ticket.order.async.topic:order-create}") String topic) {
        this.kafkaTemplate = orderKafkaTemplate;
        this.objectMapper = objectMapper;
        this.topic = topic;
    }

    @Override
    public void publish(OrderCreateEvent event) {
        String payload;
        try {
            payload = objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("订单事件序列化失败 orderNumber=" + event.orderNumber(), e);
        }
        try {
            kafkaTemplate.send(topic, event.orderNumber(), payload).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("订单事件发送被中断 orderNumber=" + event.orderNumber(), e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("订单事件发送失败 orderNumber=" + event.orderNumber(), e);
        }
    }
}
