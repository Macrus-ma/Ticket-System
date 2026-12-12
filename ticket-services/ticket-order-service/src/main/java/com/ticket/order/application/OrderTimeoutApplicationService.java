package com.ticket.order.application;

import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.repository.OrderDelayQueueRepository;
import com.ticket.order.domain.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.Set;

@Service
public class OrderTimeoutApplicationService {

    private static final Logger log = LoggerFactory.getLogger(OrderTimeoutApplicationService.class);

    private final OrderRepository orders;
    private final OrderPersistenceService persistence;
    private final OrderDelayQueueRepository delayQueue;
    private final int batchSize;

    public OrderTimeoutApplicationService(OrderRepository orders, OrderPersistenceService persistence,
                                          OrderDelayQueueRepository delayQueue,
                                          @Value("${ticket.order.delay-scan-batch:100}") int batchSize) {
        this.orders = orders;
        this.persistence = persistence;
        this.delayQueue = delayQueue;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelay = 10_000)
    public void closeExpiredOrders() {
        LocalDateTime now = LocalDateTime.now();
        Set<String> due = new LinkedHashSet<>(orders.findExpired(now, batchSize));
        try {
            due.addAll(delayQueue.findExpired(System.currentTimeMillis(), batchSize));
        } catch (RuntimeException e) {
            log.debug("Redis 延迟队列不可用，使用数据库到期记录", e);
        }
        for (String orderNumber : due) {
            try {
                Order order = orders.findByOrderNumber(orderNumber);
                if (order != null) {
                    persistence.cancel(order, now, true);
                }
            } catch (RuntimeException e) {
                log.warn("超时关单失败 orderNumber={}", orderNumber, e);
                continue;
            }
            try {
                delayQueue.remove(orderNumber);
            } catch (RuntimeException e) {
                log.debug("清理 Redis 延迟队列失败 orderNumber={}", orderNumber, e);
            }
        }
    }
}
