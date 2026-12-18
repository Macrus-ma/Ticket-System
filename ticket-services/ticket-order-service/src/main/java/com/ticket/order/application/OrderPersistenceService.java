package com.ticket.order.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.ticket.event.OrderPaidEvent;
import com.ticket.api.ticket.event.OrderPaidTicket;
import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.order.application.event.OrderCreateEvent;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderOutboxEvent;
import com.ticket.order.domain.model.OrderPaidOutboxEvent;
import com.ticket.order.domain.model.OrderRequest;
import com.ticket.order.domain.model.OrderStockTask;
import com.ticket.order.domain.repository.OrderOutboxRepository;
import com.ticket.order.domain.repository.OrderPaidEventRepository;
import com.ticket.order.domain.repository.OrderRepository;
import com.ticket.order.infrastructure.persistence.mapper.OrderRequestMapper;
import com.ticket.order.infrastructure.persistence.mapper.OrderStockTaskMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class OrderPersistenceService {

    private final OrderRepository orders;
    private final OrderRequestMapper requests;
    private final OrderOutboxRepository outbox;
    private final OrderPaidEventRepository paidEvents;
    private final OrderStockTaskMapper stockTasks;
    private final ObjectMapper objectMapper;
    private final long timeoutMinutes;
    private final TaskTracing tracing;

    public OrderPersistenceService(OrderRepository orders, OrderRequestMapper requests,
                                   OrderOutboxRepository outbox, OrderPaidEventRepository paidEvents,
                                   OrderStockTaskMapper stockTasks,
                                   ObjectMapper objectMapper, TaskTracing tracing,
                                   @Value("${ticket.order.timeout-minutes:10}") long timeoutMinutes) {
        this.orders = orders;
        this.requests = requests;
        this.outbox = outbox;
        this.paidEvents = paidEvents;
        this.stockTasks = stockTasks;
        this.objectMapper = objectMapper;
        this.timeoutMinutes = timeoutMinutes;
        this.tracing = tracing;
    }

    @Transactional
    public boolean prepare(OrderCreateEvent event) {
        if (requests.transition(event.orderNumber(), OrderRequest.REQUESTED, OrderRequest.READY, null, LocalDateTime.now()) == 0) {
            return false;
        }
        savePendingOutbox(event, false);
        return true;
    }

    /**
     * 本地落单合并事务：请求直接 REQUESTED → CREATED，同时写入发件箱与订单。
     * 发件箱事件保持 PENDING 交给 relay 异步投递 Kafka；订单在本事务提交后立即可见。
     */
    @Transactional
    public Optional<Order> prepareAndCompleteLocal(OrderCreateEvent event) {
        String orderNumber = event.orderNumber();
        if (requests.transition(orderNumber, OrderRequest.REQUESTED, OrderRequest.CREATED, null, LocalDateTime.now()) == 0) {
            return Optional.empty();
        }
        savePendingOutbox(event, true);
        Order order = event.toOrder();
        order.setExpireAt(LocalDateTime.now().plusMinutes(timeoutMinutes));
        orders.save(order);
        return Optional.of(order);
    }

    private void savePendingOutbox(OrderCreateEvent event, boolean localCompleted) {
        LocalDateTime now = LocalDateTime.now();
        OrderOutboxEvent outboxEvent;
        try {
            String payload = objectMapper.writeValueAsString(event);
            outboxEvent = localCompleted
                    ? OrderOutboxEvent.pendingLocal(event.orderNumber(), event.eventId(), payload, now)
                    : OrderOutboxEvent.pending(event.orderNumber(), event.eventId(), payload, now);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法序列化下单事件", e);
        }
        outbox.save(outboxEvent);
    }

    /**
     * 消费者与同步降级共用此事务；发件箱 CAS 同时保护升级前已有的事件。
     * <p>返回空表示本次没有产生需要调度的新订单（事件已被消费或订单已由并发消费者落库）。</p>
     */
    @Transactional
    public Optional<Order> complete(OrderCreateEvent event) {
        if (!outbox.markConsumed(event.orderNumber())) {
            return Optional.empty();
        }
        return persistIfAbsent(event);
    }

    private Optional<Order> persistIfAbsent(OrderCreateEvent event) {
        String orderNumber = event.orderNumber();
        // 消费幂等命中时只需要订单号与超时时间，避免重复加载订单明细与购票人。
        Optional<Order> existing = orders.findStatusByOrderNumber(orderNumber);
        if (existing.isPresent()) {
            return existing;
        }
        if (requests.transition(orderNumber, OrderRequest.READY, OrderRequest.CREATED, null, LocalDateTime.now()) == 0
                && requests.findByNumber(orderNumber).isPresent()) {
            return Optional.empty();
        }
        Order order = event.toOrder();
        order.setExpireAt(LocalDateTime.now().plusMinutes(timeoutMinutes));
        orders.save(order);
        return Optional.of(order);
    }

    @Transactional
    public void compensate(OrderCreateEvent event, int failureCode, String reason) {
        compensate(event, failureCode, reason, null);
    }

    @Transactional
    public void compensate(OrderCreateEvent event, int failureCode, String reason, String claimToken) {
        if (!outbox.markDead(event.orderNumber(), claimToken, reason)) {
            return;
        }
        if (requests.transition(event.orderNumber(), OrderRequest.READY, OrderRequest.COMPENSATING, failureCode, LocalDateTime.now()) == 0
                && requests.findByNumber(event.orderNumber()).isEmpty()
                && orders.findByOrderNumber(event.orderNumber()).isEmpty()) {
            enqueue(event.orderNumber(), event.programId(), event.categoryId(), event.quantity(), OrderStockTask.RELEASE);
        }
    }

    @Transactional
    public void compensateCorruptEvent(String orderNumber, int code, String claimToken) {
        if (outbox.markDead(orderNumber, claimToken, "无法反序列化下单事件")) {
            requests.transition(orderNumber, OrderRequest.READY, OrderRequest.COMPENSATING, code, LocalDateTime.now());
        }
    }

    @Transactional
    public boolean cancel(Order order, LocalDateTime now, boolean expiredOnly) {
        boolean updated = expiredOnly ? orders.cancelExpired(order.getOrderNumber(), now)
                : orders.cancel(order.getOrderNumber(), now);
        if (updated) {
            enqueue(order, OrderStockTask.RELEASE);
        }
        return updated;
    }

    @Transactional
    public boolean markPaid(Order order, LocalDateTime payTime) {
        boolean updated = orders.markPaid(order.getOrderNumber(), payTime);
        if (updated) {
            enqueue(order, OrderStockTask.CONFIRM);
            enqueuePaidEvent(order, payTime);
        }
        return updated;
    }

    @Transactional
    public boolean markRefunded(Order order) {
        boolean updated = orders.markRefunded(order.getOrderNumber());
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
        stockTasks.insert(task, LocalDateTime.now());
    }

    /**
     * 与订单置为已支付同一事务写入发件箱，保证不会出现「订单已支付但出票事件永久丢失」；
     * 投递由独立任务完成，避免远程调用进入订单事务。
     */
    private void enqueuePaidEvent(Order order, LocalDateTime payTime) {
        OrderItem item = order.getItems().getFirst();
        List<OrderPaidTicket> tickets = order.getTickets().stream().
                map(ticket -> new OrderPaidTicket(ticket.getTicketUserId(), ticket.getName(),
                        ticket.getIdNumber(), ticket.getSeatNo(), ticket.getSeatInfo())).
                toList();
        LocalDateTime eventPayTime = payTime == null ? LocalDateTime.now() : payTime;
        OrderPaidEvent event = new OrderPaidEvent(UUID.randomUUID().toString(), order.getOrderNumber(),
                order.getUserId(), order.getProgramId(), order.getProgramTitle(), order.getVenueName(),
                order.getShowTimeId(), order.getShowTime(), item.getCategoryId(), item.getCategoryName(),
                item.getPrice(), item.getQuantity(), order.getTotalAmount(), eventPayTime, tickets);
        try {
            String payload = objectMapper.writeValueAsString(event);
            paidEvents.insert(new OrderPaidOutboxEvent(order.getOrderNumber(), event.eventId(), payload,
                    0, LocalDateTime.now()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法序列化支付成功事件 orderNumber=" + order.getOrderNumber(), e);
        }
    }
}
