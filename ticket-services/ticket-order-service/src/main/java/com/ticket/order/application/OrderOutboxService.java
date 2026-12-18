package com.ticket.order.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.order.application.event.OrderCreateEvent;
import com.ticket.order.application.port.OrderEventPublisher;
import com.ticket.order.application.support.OutboxRetryPolicy;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderOutboxEvent;
import com.ticket.order.domain.model.OutboxStatus;
import com.ticket.order.domain.repository.OrderDelayQueueRepository;
import com.ticket.order.domain.repository.OrderOutboxRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 下单事件发件箱（Outbox）应用服务。
 * <p>
 * 解决的问题：异步落单里「库存已扣」和「订单落库」之间只有一条在途 Kafka 消息可依赖，
 * 进程在投递前后崩溃、broker 抖动、消费者长时间不可用时，用户会看到「下单成功但订单永远查不到」，
 * 库存也会一直被占用。
 * </p>
 * <p>
 * 方案：
 * <ol>
 *     <li><b>先记录再投递</b>：事件先落 {@code d_order_event}（与订单同分片），再发 Kafka；</li>
 *     <li><b>定时重投</b>：投递失败或已投递但迟迟没有消费确认，由巡检任务按指数退避重投；</li>
 *     <li><b>超时判死</b>：重试耗尽或超过最大存活时间，把事件置 DEAD，安排库存补偿。
 *         幂等键保留失败结果，重新下单须使用新的 clientToken。</li>
 *     <li><b>消费确认</b>：消费者落库后把事件置 CONSUMED，巡检任务据此停止重投。</li>
 * </ol>
 * 重投与消费确认都是 CAS 状态更新，重复消息由订单号唯一索引与消费端查重兜底。
 * </p>
 */
@Service
public class OrderOutboxService {

    private static final Logger log = LoggerFactory.getLogger(OrderOutboxService.class);

    private static final int CLAIM_SECONDS = 30;

    private static final String METRIC_PUBLISH = "ticket.order.outbox.publish";

    private static final String METRIC_RELAY = "ticket.order.outbox.relay";

    private final ObjectMapper objectMapper;

    private final OrderOutboxRepository outboxRepository;

    private final ObjectProvider<OrderEventPublisher> publisherProvider;

    private final OrderPersistenceService persistence;
    private final OrderCreateWaiter createWaiter;
    private final OrderDelayQueueRepository delayQueue;

    private final MeterRegistry meterRegistry;

    private final OutboxRetryPolicy retryPolicy;

    private final int batchSize;
    private final int relayParallelism;
    private final ExecutorService relayExecutor;
    private final AtomicInteger relayThreadSequence = new AtomicInteger();
    private final TaskTracing tracing;

    public OrderOutboxService(ObjectMapper objectMapper,
                              OrderOutboxRepository outboxRepository,
                              ObjectProvider<OrderEventPublisher> publisherProvider,
                              OrderPersistenceService persistence,
                              OrderCreateWaiter createWaiter,
                              OrderDelayQueueRepository delayQueue,
                              MeterRegistry meterRegistry, TaskTracing tracing,
                              @Value("${ticket.order.outbox.max-retries:8}") int maxRetries,
                              @Value("${ticket.order.outbox.base-backoff-ms:2000}") long baseBackoffMs,
                              @Value("${ticket.order.outbox.stale-after-seconds:10}") long staleAfterSeconds,
                              @Value("${ticket.order.outbox.dead-after-seconds:180}") long deadAfterSeconds,
                              @Value("${ticket.order.outbox.batch-size:500}") int batchSize,
                              @Value("${ticket.order.outbox.relay-parallelism:8}") int relayParallelism) {
        this.objectMapper = objectMapper;
        this.outboxRepository = outboxRepository;
        this.publisherProvider = publisherProvider;
        this.persistence = persistence;
        this.createWaiter = createWaiter;
        this.delayQueue = delayQueue;
        this.meterRegistry = meterRegistry;
        this.tracing = tracing;
        this.batchSize = Math.max(1, batchSize);
        this.relayParallelism = Math.max(1, relayParallelism);
        this.relayExecutor = relayParallelism <= 1 ? null : Executors.newFixedThreadPool(this.relayParallelism,
                runnable -> {
                    Thread thread = new Thread(runnable, "order-outbox-relay-" + relayThreadSequence.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
        this.retryPolicy = new OutboxRetryPolicy(maxRetries, baseBackoffMs, staleAfterSeconds, deadAfterSeconds);
    }

    public void dispatch(OrderCreateEvent event) {
        try {
            String token = claim(event.orderNumber());
            if (token != null && !publish(event, token)) {
                complete(event);
            }
        } catch (RuntimeException e) {
            log.warn("发件箱等待重试 orderNumber={}", event.orderNumber(), e);
        }
    }

    public void complete(OrderCreateEvent event) {
        Optional<Order> created = persistence.complete(event);
        created.ifPresent(order -> createWaiter.complete(order.getOrderNumber()));
        created.
                filter(order -> order.getExpireAt() != null).
                ifPresent(this::scheduleTimeout);
    }

    /** 落库订单安排超时关单；Redis 延迟队列写入失败只降级（数据库到期扫描兜底），不打断消费确认 */
    private void scheduleTimeout(Order order) {
        meterRegistry.counter(METRIC_RELAY, "result", "consumed").increment();
        try {
            delayQueue.schedule(order.getOrderNumber(),
                    Math.max(0, Duration.between(LocalDateTime.now(), order.getExpireAt()).toSeconds()));
        } catch (RuntimeException e) {
            log.debug("无法写入 Redis 延迟队列，数据库仍会关单 orderNumber={}", order.getOrderNumber(), e);
        }
    }

    public void markDeadAndCompensate(OrderCreateEvent event, String reason) {
        persistence.compensate(event, ResultCode.SERVICE_UNAVAILABLE.getCode(), reason);
        meterRegistry.counter(METRIC_RELAY, "result", "dead").increment();
    }

    /** 定时巡检：重投到期待处理事件，超时/重试耗尽的事件判死并补偿 */
    public void relay() {
        LocalDateTime now = LocalDateTime.now();
        List<OrderOutboxEvent> due = outboxRepository.findDue(now, batchSize);
        Queue<String> locallyCompleted = new ConcurrentLinkedQueue<>();
        if (relayExecutor == null) {
            for (OrderOutboxEvent event : due) {
                relayEvent(event, now, locallyCompleted);
            }
            confirmLocallyCompleted(locallyCompleted);
            return;
        }
        List<Future<?>> futures = new ArrayList<>(due.size());
        for (OrderOutboxEvent event : due) {
            futures.add(relayExecutor.submit(() -> relayEvent(event, now, locallyCompleted)));
        }
        for (Future<?> future : futures) {
            try {
                future.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (ExecutionException e) {
                log.error("发件箱并行巡检任务异常", e.getCause());
            }
        }
        confirmLocallyCompleted(locallyCompleted);
    }

    private void confirmLocallyCompleted(Queue<String> locallyCompleted) {
        outboxRepository.markConsumedBatch(List.copyOf(locallyCompleted));
    }

    private void relayEvent(OrderOutboxEvent event, LocalDateTime now, Queue<String> locallyCompleted) {
        try {
            String token = claim(event.orderNumber());
            if (token != null) {
                relayOne(event, now, token, locallyCompleted);
            }
        } catch (RuntimeException e) {
            // 单条事件处理失败不能中断整轮巡检，下一轮还会再次捞到它
            log.error("发件箱巡检处理失败 orderNumber={}", event.orderNumber(), e);
        }
    }

    @PreDestroy
    void shutdownRelayExecutor() {
        if (relayExecutor != null) {
            relayExecutor.shutdownNow();
        }
    }

    private String claim(String orderNumber) {
        LocalDateTime now = LocalDateTime.now();
        String token = UUID.randomUUID().toString();
        return outboxRepository.claim(orderNumber, token, now, now.plusSeconds(CLAIM_SECONDS)) ? token : null;
    }

    private void relayOne(OrderOutboxEvent event, LocalDateTime now, String token, Queue<String> locallyCompleted) {
        parse(event.payload()).ifPresentOrElse(
                payload -> tracing.run(payload.traceparent(), "order.outbox.relay",
                        () -> relayPayload(payload, event, now, token, locallyCompleted)),
                () -> persistence.compensateCorruptEvent(event.orderNumber(), ResultCode.INTERNAL_ERROR.getCode(), token));
    }

    private void relayPayload(OrderCreateEvent payload, OrderOutboxEvent event, LocalDateTime now, String token,
                             Queue<String> locallyCompleted) {
        boolean localOrder = event.status() == OutboxStatus.LOCAL_PENDING;
        OrderEventPublisher publisher = publisherProvider.getIfAvailable();
        if (retryPolicy.shouldBury(event, now)) {
            persistence.compensate(payload, ResultCode.SERVICE_UNAVAILABLE.getCode(), "投递失败达到上限或事件超时未落单", token);
            meterRegistry.counter(METRIC_RELAY, "result", "dead").increment();
        } else if (publisher == null) {
            complete(payload);
        } else if (publish(publisher, payload, token, localOrder)) {
            if (localOrder) {
                locallyCompleted.add(event.orderNumber());
            }
            meterRegistry.counter(METRIC_RELAY, "result", "republished").increment();
        } else {
            // 已装配发布器但本次投递失败：保留事件等待下一轮重试，不能在本地直接消费掉。
            log.warn("下单事件本次投递未成功，等待下一轮重试 orderNumber={}", payload.orderNumber());
        }
    }

    /**
     * 投递一次事件。
     * <p>成功只代表 broker 已确认；消费确认由消费者调用 {@link #complete(OrderCreateEvent)}。
     * 已投递但未消费的事件会在 stale-after-seconds 后再次进入巡检。</p>
     */
    private boolean publish(OrderCreateEvent event, String token) {
        return publish(publisherProvider.getIfAvailable(), event, token, false);
    }

    private boolean publish(OrderEventPublisher publisher, OrderCreateEvent event, String token,
                            boolean locallyCompleted) {
        if (publisher == null) {
            log.warn("未装配下单事件发布器，发件箱无法投递 orderNumber={}", event.orderNumber());
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        try {
            if (locallyCompleted) {
                publisher.publishLocallyCompleted(event);
            } else {
                publisher.publish(event);
            }
        } catch (RuntimeException e) {
            int nextRetry = currentRetryCount(event.orderNumber()) + 1;
            outboxRepository.markRetry(event.orderNumber(), token, retryPolicy.nextRetryAt(now, nextRetry), message(e));
            meterRegistry.counter(METRIC_PUBLISH, "result", "failure").increment();
            log.warn("下单事件投递失败，已安排第 {} 次重试 orderNumber={}", nextRetry, event.orderNumber(), e);
            return false;
        }
        if (!locallyCompleted) {
            outboxRepository.markSent(event.orderNumber(), token, retryPolicy.staleAt(now));
        }
        meterRegistry.counter(METRIC_PUBLISH, "result", "success").increment();
        return true;
    }

    /**
     * 反序列化发件箱事件。空载荷或损坏 JSON 返回空，由调用方判死补偿；
     * 这里 catch 的是真正的解析失败（翻译为补偿动作），不是吞异常。
     */
    private Optional<OrderCreateEvent> parse(String payload) {
        if (payload == null || payload.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(objectMapper.readValue(payload, OrderCreateEvent.class));
        } catch (JsonProcessingException e) {
            log.error("发件箱事件反序列化失败，事件将判死补偿", e);
            return Optional.empty();
        }
    }

    private int currentRetryCount(String orderNumber) {
        return outboxRepository.findByOrderNumber(orderNumber).
                map(OrderOutboxEvent::retryCount).
                orElse(0);
    }

    private String message(RuntimeException e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }
}
