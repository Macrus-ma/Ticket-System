package com.ticket.order.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.order.application.event.OrderCreateEvent;
import com.ticket.order.application.support.OrderStockReleaser;
import com.ticket.order.domain.repository.OrderIdempotencyRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 死信监听器：异步落单在重试耗尽后仍失败时，必须把已经扣掉的库存放回去，
 * 并释放幂等键，让前端用同一个 clientToken 重试。
 * <p>
 * 这里不抛异常：死信消息本身已经是最后一道兜底，再抛只会无限重投。
 * 释放失败由节目服务的库存对账任务兜底（d_stock_log 与 Redis/DB 双向核对）。
 * </p>
 */
@Component
@ConditionalOnProperty(prefix = "ticket.order.async", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OrderCreateDeadLetterListener {

    private static final Logger log = LoggerFactory.getLogger(OrderCreateDeadLetterListener.class);

    private final ObjectMapper objectMapper;
    private final OrderStockReleaser stockReleaser;
    private final OrderIdempotencyRepository idempotencyRepository;

    public OrderCreateDeadLetterListener(ObjectMapper objectMapper,
                                         OrderStockReleaser stockReleaser,
                                         OrderIdempotencyRepository idempotencyRepository) {
        this.objectMapper = objectMapper;
        this.stockReleaser = stockReleaser;
        this.idempotencyRepository = idempotencyRepository;
    }

    @KafkaListener(
            topics = "${ticket.order.async.topic:order-create}.DLT",
            groupId = "${ticket.order.async.consumer-group:ticket-order-create}-dlt")
    public void onDeadLetter(String payload) {
        try {
            OrderCreateEvent event = objectMapper.readValue(payload, OrderCreateEvent.class);
            stockReleaser.release(event.programId(), event.categoryId(), event.quantity(),
                    event.orderNumber(), "异步落单死信补偿");
            idempotencyRepository.release(event.clientToken());
            log.error("异步落单进入死信，已释放库存与幂等键 orderNumber={} userId={}",
                    event.orderNumber(), event.userId());
        } catch (Exception e) {
            log.error("死信处理失败，等待库存对账兜底 payload={}", payload, e);
        }
    }
}
