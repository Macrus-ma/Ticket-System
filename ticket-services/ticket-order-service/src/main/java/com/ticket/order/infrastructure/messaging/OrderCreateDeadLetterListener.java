package com.ticket.order.infrastructure.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.order.application.OrderOutboxService;
import com.ticket.order.application.event.OrderCreateEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** 死信推动请求进入可重试的库存补偿状态。 */
@Component
@ConditionalOnProperty(prefix = "ticket.order.async", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OrderCreateDeadLetterListener {

    private static final Logger log = LoggerFactory.getLogger(OrderCreateDeadLetterListener.class);

    private final ObjectMapper objectMapper;
    private final OrderOutboxService outboxService;

    public OrderCreateDeadLetterListener(ObjectMapper objectMapper, OrderOutboxService outboxService) {
        this.objectMapper = objectMapper;
        this.outboxService = outboxService;
    }

    @KafkaListener(
            topics = "${ticket.order.async.topic:order-create}.DLT",
            groupId = "${ticket.order.async.consumer-group:ticket-order-create}-dlt")
    public void onDeadLetter(String payload) {
        try {
            OrderCreateEvent event = objectMapper.readValue(payload, OrderCreateEvent.class);
            outboxService.markDeadAndCompensate(event, "异步落单死信补偿");
            log.warn("异步落单进入死信 orderNumber={}", event.orderNumber());
        } catch (JsonProcessingException e) {
            // 死信消息体已损坏：重试无意义，记录原堆栈后放弃，由发件箱超时判死任务兜底释放库存
            log.error("死信消息无法解析，放弃处理", e);
        } catch (RuntimeException e) {
            // 兜底：发件箱的超时判死任务还会再尝试一次，释放失败由库存对账任务兜底
            log.error("死信处理失败，等待发件箱超时补偿", e);
        }
    }
}
