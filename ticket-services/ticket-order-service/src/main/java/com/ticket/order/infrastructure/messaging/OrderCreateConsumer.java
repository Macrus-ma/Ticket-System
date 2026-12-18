package com.ticket.order.infrastructure.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.order.application.OrderOutboxService;
import com.ticket.order.application.event.OrderCreateEvent;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "ticket.order.async", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OrderCreateConsumer {

    private final ObjectMapper objectMapper;
    private final OrderOutboxService outbox;

    public OrderCreateConsumer(ObjectMapper objectMapper, OrderOutboxService outbox) {
        this.objectMapper = objectMapper;
        this.outbox = outbox;
    }

    @KafkaListener(topics = "${ticket.order.async.topic:order-create}",
            groupId = "${ticket.order.async.consumer-group:ticket-order-create}")
    public void onOrderCreate(String payload,
                              @Header(name = KafkaOrderEventPublisher.LOCAL_COMPLETED_HEADER,
                                      required = false) byte[] localCompleted) throws JsonProcessingException {
        if (localCompleted != null) {
            // 本地落单订单已提交，巡检会在 broker 确认后直接确认发件箱，消费端无需再访问数据库。
            return;
        }
        outbox.complete(objectMapper.readValue(payload, OrderCreateEvent.class));
    }
}
