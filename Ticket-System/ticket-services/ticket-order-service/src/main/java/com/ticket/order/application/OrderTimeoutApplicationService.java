package com.ticket.order.application;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.order.application.support.OrderStockReleaser;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.repository.OrderDelayQueueRepository;
import com.ticket.order.domain.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 超时关单。
 * 只扫描延迟队列里已到期的订单，不做全表扫描；
 * CAS 取消成功才释放库存，已支付/已取消的订单只清理队列，重复回调不会重复释放。
 */
@Service
public class OrderTimeoutApplicationService {

    private static final Logger log = LoggerFactory.getLogger(OrderTimeoutApplicationService.class);

    private final OrderRepository orderRepository;
    private final OrderDelayQueueRepository delayQueueRepository;
    private final OrderStockReleaser stockReleaser;
    private final int batchSize;

    public OrderTimeoutApplicationService(OrderRepository orderRepository,
                                          OrderDelayQueueRepository delayQueueRepository,
                                          OrderStockReleaser stockReleaser,
                                          @Value("${ticket.order.delay-scan-batch:100}") int batchSize) {
        this.orderRepository = orderRepository;
        this.delayQueueRepository = delayQueueRepository;
        this.stockReleaser = stockReleaser;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelay = 10_000)
    public void closeExpiredOrders() {
        List<String> expiredOrderNumbers = delayQueueRepository.findExpired(System.currentTimeMillis(), batchSize);
        for (String orderNumber : expiredOrderNumbers) {
            try {
                closeExpiredOrder(orderNumber);
            } catch (RuntimeException e) {
                // 保留在队列里等下一轮重试，避免因为一次依赖服务抖动就永久漏关单
                log.error("超时关单处理失败，保留在延迟队列等待重试 orderNumber={}", orderNumber, e);
            }
        }
    }

    private void closeExpiredOrder(String orderNumber) {
        Order order = orderRepository.findByOrderNumber(orderNumber);
        if (order == null) {
            delayQueueRepository.remove(orderNumber);
            return;
        }
        if (order.getStatus() != OrderStatus.NO_PAY) {
            delayQueueRepository.remove(orderNumber);
            return;
        }
        boolean canceled = orderRepository.cancel(orderNumber, LocalDateTime.now());
        if (canceled) {
            stockReleaser.release(order, "超时关单");
            log.info("超时订单已关闭 orderNumber={}", orderNumber);
        }
        delayQueueRepository.remove(orderNumber);
    }
}
