package com.ticket.trade.service.impl.order;

import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.entity.order.OrderItem;
import com.ticket.trade.entity.order.OrderRequest;
import com.ticket.trade.entity.order.OrderStockTask;
import com.ticket.trade.mapper.order.OrderRequestMapper;
import com.ticket.trade.mapper.order.OrderStockTaskMapper;
import com.ticket.trade.repository.order.OrderRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 订单本地事务边界。
 * <p>
 * 订单与票务合并后，下单落库、支付确认、取消/退款后的库存任务都在本地事务内完成；
 * 原 Kafka 建单与支付成功发件箱已移除，库存确认/释放任务仍保留（program 是远程服务）。
 * </p>
 */
@Service
public class OrderPersistenceService {

    private final OrderRepository orderRepository;
    private final OrderRequestMapper orderRequestMapper;
    private final OrderStockTaskMapper orderStockTaskMapper;
    private final long timeoutMinutes;
    private final TaskTracing tracing;

    public OrderPersistenceService(OrderRepository orderRepository, OrderRequestMapper orderRequestMapper,
                                   OrderStockTaskMapper orderStockTaskMapper, TaskTracing tracing,
                                   @Value("${ticket.order.timeout-minutes:10}") long timeoutMinutes) {
        this.orderRepository = orderRepository;
        this.orderRequestMapper = orderRequestMapper;
        this.orderStockTaskMapper = orderStockTaskMapper;
        this.tracing = tracing;
        this.timeoutMinutes = timeoutMinutes;
    }

    /**
     * 本地落单：请求 REQUESTED → CREATED 与订单落库在同一事务完成。
     * 返回空表示该请求已被其他线程推进或落库过，本次不重复写订单。
     */
    @Transactional
    public Optional<Order> completeLocal(Order order) {
        String orderNumber = order.getOrderNumber();
        if (orderRequestMapper.transition(orderNumber, OrderRequest.REQUESTED, OrderRequest.CREATED, null, LocalDateTime.now()) == 0) {
            return Optional.empty();
        }
        order.setExpireAt(LocalDateTime.now().plusMinutes(timeoutMinutes));
        orderRepository.save(order);
        return Optional.of(order);
    }

    @Transactional
    public boolean cancel(Order order, LocalDateTime now) {
        return releaseIfCancelled(order, orderRepository.cancel(order.getOrderNumber(), now));
    }

    @Transactional
    public boolean cancelExpired(Order order, LocalDateTime now) {
        return releaseIfCancelled(order, orderRepository.cancelExpired(order.getOrderNumber(), now));
    }

    private boolean releaseIfCancelled(Order order, boolean updated) {
        if (updated) {
            enqueue(order, OrderStockTask.RELEASE);
        }
        return updated;
    }

    @Transactional
    public boolean markPaid(Order order, LocalDateTime payTime) {
        boolean updated = orderRepository.markPaid(order.getOrderNumber(), payTime);
        if (updated) {
            enqueue(order, OrderStockTask.CONFIRM);
        }
        return updated;
    }

    @Transactional
    public boolean markRefunded(Order order) {
        boolean updated = orderRepository.markRefunded(order.getOrderNumber());
        if (updated) {
            enqueue(order, OrderStockTask.RELEASE);
        }
        return updated;
    }

    private void enqueue(Order order, String operation) {
        OrderItem item = order.getItems().getFirst();
        enqueue(order.getOrderNumber(), order.getProgramId(), item.getCategoryId(), item.getQuantity(), operation);
    }

    private void enqueue(String orderNumber, Long programId, Long categoryId, Integer quantity, String operation) {
        OrderStockTask task = new OrderStockTask();
        task.setOrderNumber(orderNumber);
        task.setProgramId(programId);
        task.setCategoryId(categoryId);
        task.setQuantity(quantity);
        task.setOperation(operation);
        task.setTraceparent(tracing.capture());
        orderStockTaskMapper.insert(task, LocalDateTime.now());
    }
}
