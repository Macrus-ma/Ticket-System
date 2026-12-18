package com.ticket.order.application.job;

import com.ticket.order.domain.model.OrderPaidOutboxEvent;
import com.ticket.order.domain.repository.OrderPaidEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 支付成功发件箱投递任务：投递到 Kafka 后标记已投递；失败按退避重试。
 * 与下单异步开关共用 Kafka 生产者；关闭异步下单时该任务不运行，由票务侧补票任务兜底出票。
 */
@Component
@ConditionalOnProperty(prefix = "ticket.order.async", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OrderPaidEventRelayJob {

    private static final Logger log = LoggerFactory.getLogger(OrderPaidEventRelayJob.class);
    private static final long SEND_TIMEOUT_SECONDS = 5;
    private static final int MAX_ERROR_LENGTH = 500;

    private final OrderPaidEventRepository events;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final String topic;
    private final int batchSize;

    public OrderPaidEventRelayJob(OrderPaidEventRepository events,
                                  KafkaTemplate<String, String> kafkaTemplate,
                                  @Value("${ticket.order.paid-topic:order-paid}") String topic,
                                  @Value("${ticket.order.paid-relay-batch-size:100}") int batchSize) {
        this.events = events;
        this.kafkaTemplate = kafkaTemplate;
        this.topic = topic;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${ticket.order.paid-relay-interval-ms:1000}")
    public void relay() {
        LocalDateTime now = LocalDateTime.now();
        List<OrderPaidOutboxEvent> due = events.findDue(now, batchSize);
        for (OrderPaidOutboxEvent event : due) {
            relayOne(event, now);
        }
    }

    private void relayOne(OrderPaidOutboxEvent event, LocalDateTime now) {
        String token = UUID.randomUUID().toString();
        try {
            if (events.claim(event.orderNumber(), token, now, now.plusSeconds(30)) == 0) {
                return;
            }
            try {
                kafkaTemplate.send(topic, event.orderNumber(), event.payload()).
                        get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                events.markPublished(event.orderNumber(), token);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                markRetry(event, token, "投递线程被中断");
            } catch (ExecutionException | TimeoutException e) {
                markRetry(event, token, e.getMessage());
            } catch (RuntimeException e) {
                markRetry(event, token, e.getMessage());
            }
        } catch (RuntimeException e) {
            log.warn("支付成功事件投递任务处理失败，等待下一轮重试 orderNumber={}", event.orderNumber(), e);
        }
    }

    private void markRetry(OrderPaidOutboxEvent event, String token, String error) {
        // 指数退避封顶 60 秒，减少 Kafka 长时间不可用时的无效重试压力
        long delaySeconds = Math.min(60L, 1L << Math.min(event.retryCount(), 6));
        String message = error == null ? "未知错误" : error.length() > MAX_ERROR_LENGTH
                ? error.substring(0, MAX_ERROR_LENGTH) : error;
        events.markRetry(event.orderNumber(), token, LocalDateTime.now().plusSeconds(delaySeconds), message);
        log.warn("支付成功事件投递失败，{} 秒后重试 orderNumber={} retryCount={}",
                delaySeconds, event.orderNumber(), event.retryCount() + 1);
    }
}
