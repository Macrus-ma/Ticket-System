package com.ticket.ticket.infrastructure.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.ticket.event.OrderPaidEvent;
import com.ticket.ticket.application.TicketIssuanceService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 消费订单支付成功事件并幂等出票。消费失败交给 Kafka 重试，最终由票务侧定时补票兜底。
 */
@Component
public class OrderPaidEventConsumer {

    private final ObjectMapper objectMapper;
    private final TicketIssuanceService issuanceService;

    public OrderPaidEventConsumer(ObjectMapper objectMapper, TicketIssuanceService issuanceService) {
        this.objectMapper = objectMapper;
        this.issuanceService = issuanceService;
    }

    @KafkaListener(topics = "${ticket.ticket.order-paid-topic:order-paid}",
            groupId = "${spring.kafka.consumer.group-id:ticket-order-paid}")
    public void onOrderPaid(String payload) throws JsonProcessingException {
        OrderPaidEvent event = objectMapper.readValue(payload, OrderPaidEvent.class);
        issuanceService.issue(event);
    }
}
