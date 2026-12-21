package com.ticket.trade.service.impl.order;

import com.ticket.trade.repository.order.OrderDelayQueueRepository;
import com.ticket.trade.repository.order.OrderRepository;
import com.ticket.trade.service.order.OrderTimeoutApplicationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.Set;

@Service
public class OrderTimeoutApplicationServiceImpl implements OrderTimeoutApplicationService {

    private static final Logger log = LoggerFactory.getLogger(OrderTimeoutApplicationServiceImpl.class);

    private final OrderRepository orderRepository;
    private final OrderPersistenceService orderPersistenceService;
    private final OrderDelayQueueRepository orderDelayQueueRepository;
    private final int batchSize;

    public OrderTimeoutApplicationServiceImpl(OrderRepository orderRepository, OrderPersistenceService orderPersistenceService,
                                          OrderDelayQueueRepository orderDelayQueueRepository,
                                          @Value("${ticket.order.delay-scan-batch:100}") int batchSize) {
        this.orderRepository = orderRepository;
        this.orderPersistenceService = orderPersistenceService;
        this.orderDelayQueueRepository = orderDelayQueueRepository;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelay = 10_000)
    @Override
    public void closeExpiredOrders() {
        LocalDateTime now = LocalDateTime.now();
        Set<String> due = new LinkedHashSet<>(orderRepository.findExpired(now, batchSize));
        try {
            due.addAll(orderDelayQueueRepository.findExpired(System.currentTimeMillis(), batchSize));
        } catch (RuntimeException e) {
            log.debug("Redis 延迟队列不可用，使用数据库到期记录", e);
        }
        for (String orderNumber : due) {
            try {
                // 查不到订单（例如已人工删除的脏数据）直接跳过本条，不影响其余订单关单
                orderRepository.findByOrderNumber(orderNumber).ifPresent(order -> orderPersistenceService.cancelExpired(order, now));
            } catch (RuntimeException e) {
                log.warn("超时关单失败 orderNumber={}", orderNumber, e);
                continue;
            }
            try {
                orderDelayQueueRepository.remove(orderNumber);
            } catch (RuntimeException e) {
                log.debug("清理 Redis 延迟队列失败 orderNumber={}", orderNumber, e);
            }
        }
    }
}
