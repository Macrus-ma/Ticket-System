package com.ticket.order.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderPage;
import com.ticket.order.domain.model.OrderTicketUser;
import com.ticket.order.domain.repository.OrderRepository;
import com.ticket.order.infrastructure.persistence.converter.OrderConverter;
import com.ticket.order.infrastructure.persistence.mapper.OrderItemMapper;
import com.ticket.order.infrastructure.persistence.mapper.OrderMapper;
import com.ticket.order.infrastructure.persistence.mapper.OrderTicketUserMapper;
import com.ticket.order.infrastructure.persistence.po.OrderItemPO;
import com.ticket.order.infrastructure.persistence.po.OrderPO;
import com.ticket.order.infrastructure.persistence.po.OrderTicketUserPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 订单仓储实现，按订单号加载订单明细和购票人。
 */
@Repository
public class OrderRepositoryImpl implements OrderRepository {

    private final OrderMapper orderMapper;
    private final OrderConverter orderConverter;
    private final OrderItemMapper orderItemMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;

    public OrderRepositoryImpl(OrderMapper orderMapper,
                               OrderItemMapper orderItemMapper,
                               OrderTicketUserMapper orderTicketUserMapper,
                               OrderConverter orderConverter) {
        this.orderMapper = orderMapper;
        this.orderConverter = orderConverter;
        this.orderItemMapper = orderItemMapper;
        this.orderTicketUserMapper = orderTicketUserMapper;
    }

    @Override
    public void save(Order order) {
        long orderId = SnowflakeIdGenerator.getInstance().nextId();

        orderMapper.insert(orderConverter.toPO(order, orderId));

        for (OrderItem item : order.getItems()) {
            orderItemMapper.insert(orderConverter.toPO(item, SnowflakeIdGenerator.getInstance().nextId(),
                    orderId, order.getOrderNumber()));
        }

        for (OrderTicketUser ticket : order.getTickets()) {
            orderTicketUserMapper.insert(orderConverter.toPO(ticket, SnowflakeIdGenerator.getInstance().nextId(),
                    orderId, order.getOrderNumber()));
        }
    }

    @Override
    public Optional<Order> findByOrderNumber(String orderNumber) {
        OrderPO po = orderMapper.selectOne(new LambdaQueryWrapper<OrderPO>().
                eq(OrderPO::getOrderNumber, orderNumber));
        return attachChildren(po);
    }

    @Override
    public Optional<java.time.LocalDateTime> findCreateTime(String orderNumber) {
        OrderPO po = orderMapper.selectOne(new LambdaQueryWrapper<OrderPO>().
                select(OrderPO::getCreateTime).
                eq(OrderPO::getOrderNumber, orderNumber));
        return Optional.ofNullable(po).map(OrderPO::getCreateTime);
    }

    @Override
    public Optional<Order> findStatusByOrderNumber(String orderNumber) {
        OrderPO po = orderMapper.selectOne(new LambdaQueryWrapper<OrderPO>().
                select(OrderPO::getOrderNumber, OrderPO::getUserId, OrderPO::getStatus,
                        OrderPO::getPayTime, OrderPO::getCancelTime, OrderPO::getExpireAt).
                eq(OrderPO::getOrderNumber, orderNumber));
        return Optional.ofNullable(po).map(orderConverter::toDomain);
    }

    @Override
    public Optional<Order> findByClientToken(Long userId, String clientToken) {
        if (userId == null || clientToken == null || clientToken.isBlank()) {
            // 缺分片键会把查询广播到全部物理分片，属于调用错误，直接失败而不是静默返回“查不到”
            throw new BusinessException(ResultCode.PARAM_ERROR, "按幂等键查询订单必须携带 userId 与 clientToken");
        }
        OrderPO po = orderMapper.selectOne(new LambdaQueryWrapper<OrderPO>().
                eq(OrderPO::getUserId, userId).
                eq(OrderPO::getClientToken, clientToken));
        return attachChildren(po);
    }

    @Override
    public Optional<Order> findLatestByUserId(Long userId) {
        OrderPO po = orderMapper.selectOne(new LambdaQueryWrapper<OrderPO>().
                eq(OrderPO::getUserId, userId).
                orderByDesc(OrderPO::getCreateTime, OrderPO::getId).
                last("LIMIT 1"));
        return attachChildren(po);
    }

    @Override
    public OrderPage pageByUserId(Long userId, Integer status, int page, int size) {
        LambdaQueryWrapper<OrderPO> wrapper = new LambdaQueryWrapper<OrderPO>().
                eq(OrderPO::getUserId, userId).
                eq(status != null, OrderPO::getStatus, status).
                orderByDesc(OrderPO::getCreateTime, OrderPO::getId);

        Page<OrderPO> pageResult = orderMapper.selectPage(new Page<>(page, size), wrapper);
        List<Order> orders = new ArrayList<>(pageResult.getRecords().size());
        for (OrderPO po : pageResult.getRecords()) {
            orders.add(orderConverter.toDomain(po));
        }
        attachChildren(orders);
        return new OrderPage(orders, pageResult.getTotal(), page, size);
    }

    /**
     * 对账扫描：时间窗口 + keyset 游标 + LIMIT。
     * <p>
     * 游标条件写成 (create_time &gt; ? OR (create_time = ? AND order_number &gt; ?))，
     * 保证窗口内严格递增且不会重复；按 create_time、order_number 排序后广播查询由
     * ShardingSphere 归并再截断，因此每页条数在应用侧仍然可控。
     * </p>
     */
    @Override
    public List<Order> findCreatedBetween(LocalDateTime from, LocalDateTime to,
                                          LocalDateTime cursorCreateTime, String cursorOrderNumber, int limit) {
        LambdaQueryWrapper<OrderPO> wrapper = new LambdaQueryWrapper<OrderPO>().
                ge(OrderPO::getCreateTime, from).
                lt(OrderPO::getCreateTime, to).
                and(cursorCreateTime != null, condition -> condition.
                        gt(OrderPO::getCreateTime, cursorCreateTime).
                        or(sameTime -> sameTime.
                                eq(OrderPO::getCreateTime, cursorCreateTime).
                                gt(OrderPO::getOrderNumber, cursorOrderNumber))).
                orderByAsc(OrderPO::getCreateTime, OrderPO::getOrderNumber).
                last("LIMIT " + Math.max(1, limit));

        List<Order> orders = new ArrayList<>();
        for (OrderPO po : orderMapper.selectList(wrapper)) {
            orders.add(orderConverter.toDomain(po));
        }
        return orders;
    }

    @Override
    public List<Order> findPaidAfter(LocalDateTime fromPayTime, LocalDateTime afterPayTime,
                                     String afterOrderNumber, int limit) {
        LambdaQueryWrapper<OrderPO> wrapper = new LambdaQueryWrapper<OrderPO>().
                eq(OrderPO::getStatus, OrderStatus.PAID.getCode()).
                ge(fromPayTime != null, OrderPO::getPayTime, fromPayTime).
                and(afterPayTime != null, condition -> condition.
                        gt(OrderPO::getPayTime, afterPayTime).
                        or(sameTime -> sameTime.
                                eq(OrderPO::getPayTime, afterPayTime).
                                gt(OrderPO::getOrderNumber, afterOrderNumber == null ? "" : afterOrderNumber))).
                orderByAsc(OrderPO::getPayTime, OrderPO::getOrderNumber).
                last("LIMIT " + Math.max(1, limit));
        List<Order> orders = new ArrayList<>();
        for (OrderPO po : orderMapper.selectList(wrapper)) {
            orders.add(orderConverter.toDomain(po));
        }
        attachChildren(orders);
        return orders;
    }

    @Override
    public List<String> findExpired(LocalDateTime now, int limit) {
        return orderMapper.findExpired(now, limit);
    }

    @Override
    public boolean cancelExpired(String orderNumber, LocalDateTime now) {
        return orderMapper.cancelExpired(orderNumber, now) > 0;
    }

    @Override
    public boolean cancel(String orderNumber, LocalDateTime cancelTime) {
        return orderMapper.cancelByOrderNumber(orderNumber, cancelTime) > 0;
    }

    @Override
    public boolean markPaid(String orderNumber, LocalDateTime payTime) {
        return orderMapper.payByOrderNumber(orderNumber, payTime) > 0;
    }

    @Override
    public boolean markRefunded(String orderNumber) {
        return orderMapper.refundByOrderNumber(orderNumber) > 0;
    }

    @Override
    public Optional<Order> lockByOrderNumber(String orderNumber) {
        return attachChildren(orderMapper.lockByOrderNumber(orderNumber));
    }

    @Override
    public boolean applyRefund(String orderNumber, int expectedStatus, int newStatus,
                               java.math.BigDecimal amount, int ticketCount) {
        return orderMapper.applyRefund(orderNumber, expectedStatus, newStatus, amount, ticketCount) > 0;
    }

    @Override
    public boolean applyChangeSupplement(String orderNumber, java.math.BigDecimal amount) {
        return orderMapper.applyChangeSupplement(orderNumber, amount) > 0;
    }

    @Override
    public boolean applyChangeRefund(String orderNumber, java.math.BigDecimal amount) {
        return orderMapper.applyChangeRefund(orderNumber, amount) > 0;
    }

    private Optional<Order> attachChildren(OrderPO po) {
        return Optional.ofNullable(po).map(converted -> {
            Order order = orderConverter.toDomain(converted);
            attachChildren(List.of(order));
            return order;
        });
    }

    /** 列表页一次性按订单号批量查明细和购票人，避免逐单查询造成 N+1 */
    private void attachChildren(List<Order> orders) {
        if (orders.isEmpty()) {
            return;
        }
        List<String> orderNumbers = orders.stream().map(Order::getOrderNumber).toList();

        Map<String, List<OrderItem>> itemMap = new HashMap<>();
        for (OrderItemPO po : orderItemMapper.selectList(new LambdaQueryWrapper<OrderItemPO>().
                in(OrderItemPO::getOrderNumber, orderNumbers))) {
            itemMap.computeIfAbsent(po.getOrderNumber(), key -> new ArrayList<>()).
                    add(orderConverter.toDomain(po));
        }

        Map<String, List<OrderTicketUser>> ticketMap = new HashMap<>();
        for (OrderTicketUserPO po : orderTicketUserMapper.selectList(new LambdaQueryWrapper<OrderTicketUserPO>().
                in(OrderTicketUserPO::getOrderNumber, orderNumbers))) {
            ticketMap.computeIfAbsent(po.getOrderNumber(), key -> new ArrayList<>()).
                    add(orderConverter.toDomain(po));
        }

        for (Order order : orders) {
            order.setItems(itemMap.getOrDefault(order.getOrderNumber(), new ArrayList<>()));
            order.setTickets(ticketMap.getOrDefault(order.getOrderNumber(), new ArrayList<>()));
        }
    }
}
