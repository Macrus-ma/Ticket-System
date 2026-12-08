package com.ticket.order.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.order.application.event.OrderCreateEvent;
import com.ticket.order.application.port.OrderEventPublisher;
import com.ticket.order.application.support.OutboxRetryPolicy;
import com.ticket.order.application.support.OrderStockReleaser;
import com.ticket.order.domain.model.OrderOutboxEvent;
import com.ticket.order.domain.repository.OrderIdempotencyRepository;
import com.ticket.order.domain.repository.OrderOutboxRepository;
import com.ticket.order.domain.repository.OrderRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 下单事件发件箱（Outbox）应用服务。
 * <p>
 * 解决的问题：V4 异步落单里「库存已扣」和「订单落库」之间只有一条在途 Kafka 消息可依赖，
 * 进程在投递前后崩溃、broker 抖动、消费者长时间不可用时，用户会看到「下单成功但订单永远查不到」，
 * 库存也会一直被占用。
 * </p>
 * <p>
 * 方案：
 * <ol>
 *     <li><b>先记录再投递</b>：事件先落 {@code d_order_event}（与订单同分片），再发 Kafka；</li>
 *     <li><b>定时重投</b>：投递失败或已投递但迟迟没有消费确认，由巡检任务按指数退避重投；</li>
 *     <li><b>超时判死</b>：重试耗尽或超过最大存活时间，把事件置 DEAD，并释放库存、释放幂等键，
 *         让用户用同一个 clientToken 重试，而不是出现「扣了票却查不到单」；</li>
 *     <li><b>消费确认</b>：消费者落库后把事件置 CONSUMED，巡检任务据此停止重投。</li>
 * </ol>
 * 重投与消费确认都是 CAS 状态更新，重复消息由订单号唯一索引与消费端查重兜底。
 * </p>
 */
@Service
public class OrderOutboxService {

    private static final Logger log = LoggerFactory.getLogger(OrderOutboxService.class);

    private static final String METRIC_PUBLISH = "ticket.order.outbox.publish";

    private static final String METRIC_RELAY = "ticket.order.outbox.relay";

    private final ObjectMapper objectMapper;

    private final OrderOutboxRepository outboxRepository;

    private final ObjectProvider<OrderEventPublisher> publisherProvider;

    private final OrderStockReleaser stockReleaser;

    private final OrderIdempotencyRepository idempotencyRepository;

    private final OrderRepository orderRepository;

    private final MeterRegistry meterRegistry;

    private final OutboxRetryPolicy retryPolicy;

    private final int maxRetries;

    private final int batchSize;

    public OrderOutboxService(ObjectMapper objectMapper,
                              OrderOutboxRepository outboxRepository,
                              ObjectProvider<OrderEventPublisher> publisherProvider,
                              OrderStockReleaser stockReleaser,
                              OrderIdempotencyRepository idempotencyRepository,
                              OrderRepository orderRepository,
                              MeterRegistry meterRegistry,
                              @Value("${ticket.order.outbox.max-retries:8}") int maxRetries,
                              @Value("${ticket.order.outbox.base-backoff-ms:2000}") long baseBackoffMs,
                              @Value("${ticket.order.outbox.stale-after-seconds:10}") long staleAfterSeconds,
                              @Value("${ticket.order.outbox.dead-after-seconds:180}") long deadAfterSeconds,
                              @Value("${ticket.order.outbox.batch-size:100}") int batchSize) {
        this.objectMapper = objectMapper;
        this.outboxRepository = outboxRepository;
        this.publisherProvider = publisherProvider;
        this.stockReleaser = stockReleaser;
        this.idempotencyRepository = idempotencyRepository;
        this.orderRepository = orderRepository;
        this.meterRegistry = meterRegistry;
        this.maxRetries = Math.max(1, maxRetries);
        this.batchSize = Math.max(1, batchSize);
        this.retryPolicy = new OutboxRetryPolicy(maxRetries, baseBackoffMs, staleAfterSeconds, deadAfterSeconds);
    }

    /**
     * 记录事件并立即尝试投递一次。
     *
     * @return true 表示已被 broker 确认；false 表示事件已落库但投递失败（由重投任务接管）
     */
    public boolean recordAndPublish(OrderCreateEvent event) {
        String payload;
        try {
            payload = objectMapper.writeValueAsString(event);
        } catch (Exception e) {
            log.error("下单事件序列化失败，无法写入发件箱 orderNumber={}", event.orderNumber(), e);
            return false;
        }
        try {
            outboxRepository.save(OrderOutboxEvent.pending(
                    event.orderNumber(), event.eventId(), payload, LocalDateTime.now()));
        } catch (RuntimeException e) {
            // 发件箱写不进去时退回同步落库，至少保证订单不丢；库存由同步落库失败分支补偿
            log.warn("下单事件写入发件箱失败，降级同步落库 orderNumber={}", event.orderNumber(), e);
            return false;
        }
        return publish(event);
    }

    /** 消费成功（或确认订单已存在）后停止重投 */
    public void markConsumed(String orderNumber) {
        if (outboxRepository.markConsumed(orderNumber)) {
            meterRegistry.counter(METRIC_RELAY, "result", "consumed").increment();
        }
    }

    /** 事件是否已被判死：消费者据此丢弃迟到的重复消息，避免「库存已释放又重新落单」 */
    public boolean isDead(String orderNumber) {
        OrderOutboxEvent event = outboxRepository.findByOrderNumber(orderNumber);
        return event != null && event.isDead();
    }

    /** 死信补偿：把事件置 DEAD 并释放库存与幂等键（死信监听器调用） */
    public void markDeadAndCompensate(OrderCreateEvent event, String reason) {
        buryByEvent(event, reason);
    }

    /** 同步降级落库也失败时调用：库存已由降级路径释放，这里只关掉重投，避免事件复活 */
    public void markDeadWithoutCompensation(String orderNumber, String reason) {
        if (outboxRepository.markDead(orderNumber, reason)) {
            meterRegistry.counter(METRIC_RELAY, "result", "dead").increment();
            log.error("发件箱事件判死（不重复补偿库存）orderNumber={} reason={}", orderNumber, reason);
        }
    }

    /** 定时巡检：重投到期待处理事件，超时/重试耗尽的事件判死并补偿 */
    public void relay() {
        LocalDateTime now = LocalDateTime.now();
        List<OrderOutboxEvent> due = outboxRepository.findDue(now, batchSize);
        for (OrderOutboxEvent event : due) {
            try {
                relayOne(event, now);
            } catch (RuntimeException e) {
                // 单条事件处理失败不能中断整轮巡检，下一轮还会再次捞到它
                log.error("发件箱巡检处理失败 orderNumber={}", event.orderNumber(), e);
            }
        }
    }

    private void relayOne(OrderOutboxEvent event, LocalDateTime now) {
        if (retryPolicy.shouldBury(event, now)) {
            buryByRow(event, "投递失败达到上限或事件超时未落单");
            return;
        }
        OrderCreateEvent payload = parse(event.payload());
        if (payload == null) {
            buryByRow(event, "事件报文损坏，无法重投");
            return;
        }
        if (publish(payload)) {
            meterRegistry.counter(METRIC_RELAY, "result", "republished").increment();
            return;
        }
        // 投递失败已记录失败次数；达到上限时直接判死，不必等下一轮
        OrderOutboxEvent latest = outboxRepository.findByOrderNumber(event.orderNumber());
        if (latest != null && latest.retryCount() >= maxRetries) {
            buryByRow(latest, "投递重试次数耗尽");
        }
    }

    /**
     * 投递一次事件。
     * <p>成功只代表 broker 已确认；消费确认由消费者调用 {@link #markConsumed(String)}。
     * 已投递但未消费的事件会在 stale-after-seconds 后再次进入巡检。</p>
     */
    private boolean publish(OrderCreateEvent event) {
        OrderEventPublisher publisher = publisherProvider.getIfAvailable();
        if (publisher == null) {
            log.warn("未装配下单事件发布器，发件箱无法投递 orderNumber={}", event.orderNumber());
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        try {
            publisher.publish(event);
            outboxRepository.markSent(event.orderNumber(), retryPolicy.staleAt(now));
            meterRegistry.counter(METRIC_PUBLISH, "result", "success").increment();
            return true;
        } catch (RuntimeException e) {
            int nextRetry = currentRetryCount(event.orderNumber()) + 1;
            outboxRepository.markRetry(event.orderNumber(), retryPolicy.nextRetryAt(now, nextRetry), message(e));
            meterRegistry.counter(METRIC_PUBLISH, "result", "failure").increment();
            log.warn("下单事件投递失败，已安排第 {} 次重试 orderNumber={}", nextRetry, event.orderNumber(), e);
            return false;
        }
    }

    /** 判死并补偿：订单已存在的场景不释放库存，只把事件收口为已消费 */
    private void buryByRow(OrderOutboxEvent event, String reason) {
        if (orderRepository.findByOrderNumber(event.orderNumber()) != null) {
            outboxRepository.markConsumed(event.orderNumber());
            log.info("发件箱事件对应订单已存在，收口为已消费 orderNumber={}", event.orderNumber());
            return;
        }
        if (!outboxRepository.markDead(event.orderNumber(), reason)) {
            return;
        }
        OrderCreateEvent payload = parse(event.payload());
        if (payload == null) {
            log.error("事件报文损坏，无法释放库存，交给库存对账兜底 orderNumber={}", event.orderNumber());
            return;
        }
        compensate(payload, reason);
    }

    private void buryByEvent(OrderCreateEvent event, String reason) {
        if (orderRepository.findByOrderNumber(event.orderNumber()) != null) {
            outboxRepository.markConsumed(event.orderNumber());
            return;
        }
        if (!outboxRepository.markDead(event.orderNumber(), reason)) {
            return;
        }
        compensate(event, reason);
    }

    private void compensate(OrderCreateEvent event, String reason) {
        stockReleaser.release(event.programId(), event.categoryId(), event.quantity(),
                event.orderNumber(), reason);
        idempotencyRepository.release(event.clientToken());
        meterRegistry.counter(METRIC_RELAY, "result", "dead").increment();
        log.error("发件箱事件判死并释放库存 orderNumber={} userId={} reason={}",
                event.orderNumber(), event.userId(), reason);
    }

    private OrderCreateEvent parse(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(payload, OrderCreateEvent.class);
        } catch (Exception e) {
            log.error("发件箱事件反序列化失败", e);
            return null;
        }
    }

    private int currentRetryCount(String orderNumber) {
        OrderOutboxEvent event = outboxRepository.findByOrderNumber(orderNumber);
        return event == null ? 0 : event.retryCount();
    }

    private String message(RuntimeException e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }
}
