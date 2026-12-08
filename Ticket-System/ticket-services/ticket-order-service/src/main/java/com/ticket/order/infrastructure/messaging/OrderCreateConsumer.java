package com.ticket.order.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.order.application.OrderOutboxService;
import com.ticket.order.application.OrderPersistenceService;
import com.ticket.order.application.event.OrderCreateEvent;
import com.ticket.order.application.support.OrderStockReleaser;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderTicketUser;
import com.ticket.order.domain.repository.OrderDelayQueueRepository;
import com.ticket.order.domain.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 下单事件消费者（V4 异步落单）。
 * <p>
 * 语义：
 * <ul>
 *     <li>至少一次投递 ⇒ 先按订单号查重，重复消息直接忽略；</li>
 *     <li>落库成功后写延迟队列（超时关单），保证「有订单必有超时任务」；</li>
 *     <li>消息延迟超过阈值（默认 5s）说明积压严重，此时库存很可能早已被其他请求占走，
 *         直接落库为「已取消」并释放库存，避免出现"支付成功但票早没了"；</li>
 *     <li>落库异常交给容器重试，重试耗尽进 DLT 由死信监听器补偿，不在这里吞异常。</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(prefix = "ticket.order.async", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OrderCreateConsumer {

    private static final Logger log = LoggerFactory.getLogger(OrderCreateConsumer.class);

    private final ObjectMapper objectMapper;
    private final OrderRepository orderRepository;
    private final OrderPersistenceService orderPersistenceService;
    private final OrderDelayQueueRepository delayQueueRepository;
    private final OrderStockReleaser stockReleaser;
    private final OrderOutboxService outboxService;
    private final long timeoutMinutes;
    private final long staleThresholdMs;

    public OrderCreateConsumer(ObjectMapper objectMapper,
                               OrderRepository orderRepository,
                               OrderPersistenceService orderPersistenceService,
                               OrderDelayQueueRepository delayQueueRepository,
                               OrderStockReleaser stockReleaser,
                               OrderOutboxService outboxService,
                               @Value("${ticket.order.timeout-minutes:10}") long timeoutMinutes,
                               @Value("${ticket.order.async.stale-threshold-ms:5000}") long staleThresholdMs) {
        this.objectMapper = objectMapper;
        this.orderRepository = orderRepository;
        this.orderPersistenceService = orderPersistenceService;
        this.delayQueueRepository = delayQueueRepository;
        this.stockReleaser = stockReleaser;
        this.outboxService = outboxService;
        this.timeoutMinutes = timeoutMinutes;
        this.staleThresholdMs = staleThresholdMs;
    }

    @KafkaListener(
            topics = "${ticket.order.async.topic:order-create}",
            groupId = "${ticket.order.async.consumer-group:ticket-order-create}")
    public void onOrderCreate(String payload) {
        OrderCreateEvent event = parse(payload);
        if (event == null || event.orderNumber() == null || event.userId() == null) {
            log.error("订单事件缺少关键字段，丢弃 payload={}", payload);
            return;
        }
        Order existing = orderRepository.findByOrderNumber(event.orderNumber());
        if (existing != null) {
            log.info("订单事件重复投递，已落库忽略 orderNumber={}", event.orderNumber());
            outboxService.markConsumed(event.orderNumber());
            return;
        }
        if (outboxService.isDead(event.orderNumber())) {
            // 发件箱已判死并释放过库存，迟到的重复消息不能再落单，否则会出现「库存已退、订单还在」
            log.warn("发件箱事件已判死，丢弃迟到的重复消息 orderNumber={}", event.orderNumber());
            return;
        }

        Order order = toDomain(event);
        long lagMs = event.createdAt() == null ? 0 : Duration.between(event.createdAt(), LocalDateTime.now()).toMillis();
        if (lagMs > staleThresholdMs) {
            voidStaleOrder(order, event, lagMs);
            return;
        }
        try {
            orderPersistenceService.save(order);
        } catch (DuplicateKeyException e) {
            log.info("并发重复落库，忽略本次事件 orderNumber={}", event.orderNumber());
            outboxService.markConsumed(event.orderNumber());
            return;
        }
        outboxService.markConsumed(order.getOrderNumber());
        delayQueueRepository.schedule(order.getOrderNumber(), timeoutMinutes * 60L);
        log.info("异步落单完成 orderNumber={} userId={} lag={}ms", order.getOrderNumber(), order.getUserId(), lagMs);
    }

    /** 消息积压超过阈值：落「已取消」并释放库存，保证订单号可查、库存不泄漏 */
    private void voidStaleOrder(Order order, OrderCreateEvent event, long lagMs) {
        order.setStatus(OrderStatus.CANCEL);
        order.setCancelTime(LocalDateTime.now());
        try {
            orderPersistenceService.save(order);
        } catch (DuplicateKeyException e) {
            log.info("判废时发现订单已存在，忽略 orderNumber={}", event.orderNumber());
            outboxService.markConsumed(event.orderNumber());
            return;
        }
        outboxService.markConsumed(event.orderNumber());
        stockReleaser.release(order.getProgramId(), event.categoryId(), event.quantity(),
                order.getOrderNumber(), "事件延迟判废");
        log.warn("订单事件延迟 {}ms 超过阈值 {}ms，已判废并释放库存 orderNumber={}",
                lagMs, staleThresholdMs, order.getOrderNumber());
    }

    private OrderCreateEvent parse(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(payload, OrderCreateEvent.class);
        } catch (Exception e) {
            log.error("订单事件反序列化失败 payload={}", payload, e);
            return null;
        }
    }

    private Order toDomain(OrderCreateEvent event) {
        Order order = new Order();
        order.setOrderNumber(event.orderNumber());
        order.setClientToken(event.clientToken());
        order.setUserId(event.userId());
        order.setProgramId(event.programId());
        order.setProgramTitle(nullToEmpty(event.programTitle()));
        order.setVenueName(nullToEmpty(event.venueName()));
        order.setShowTime(event.showTime());
        order.setTotalAmount(event.totalAmount());
        order.setStatus(OrderStatus.of(event.status() == null ? OrderStatus.NO_PAY.getCode() : event.status()));
        for (OrderCreateEvent.Item item : event.items() == null ? java.util.List.<OrderCreateEvent.Item>of() : event.items()) {
            order.getItems().add(new OrderItem(item.categoryId(), item.categoryName(), item.price(), item.quantity()));
        }
        for (OrderCreateEvent.Ticket ticket : event.tickets() == null ? java.util.List.<OrderCreateEvent.Ticket>of() : event.tickets()) {
            order.getTickets().add(new OrderTicketUser(ticket.ticketUserId(), ticket.name(), ticket.idNumber(), ticket.seatInfo()));
        }
        return order;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
