package com.ticket.trade.repository.impl.order;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.dto.order.OrderPage;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.entity.order.OrderItem;
import com.ticket.trade.entity.order.OrderTicketUser;
import com.ticket.trade.mapper.order.OrderItemMapper;
import com.ticket.trade.mapper.order.OrderMapper;
import com.ticket.trade.mapper.order.OrderTicketUserMapper;
import com.ticket.trade.repository.order.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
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
@RequiredArgsConstructor
public class OrderRepositoryImpl extends ServiceImpl<OrderMapper, Order> implements OrderRepository {

    private final OrderItemMapper orderItemMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;

    @Override
    public boolean save(Order order) {
        baseMapper.insert(order);
        for (OrderItem item : order.getItems()) {
            item.setId(null);
            item.setOrderId(order.getId());
            item.setOrderNumber(order.getOrderNumber());
            orderItemMapper.insert(item);
        }
        for (OrderTicketUser ticket : order.getTickets()) {
            ticket.setId(null);
            ticket.setOrderId(order.getId());
            ticket.setOrderNumber(order.getOrderNumber());
            orderTicketUserMapper.insert(ticket);
        }
        return true;
    }

    @Override
    public Optional<Order> findByOrderNumber(String orderNumber) {
        Order order = baseMapper.selectOne(new LambdaQueryWrapper<Order>().
                eq(Order::getOrderNumber, orderNumber));
        return attachChildren(order);
    }

    @Override
    public Optional<Order> findStatusByOrderNumber(String orderNumber) {
        Order order = baseMapper.selectOne(new LambdaQueryWrapper<Order>().
                select(Order::getOrderNumber, Order::getUserId, Order::getStatus,
                        Order::getPayTime, Order::getIssueNextAttemptAt, Order::getCancelTime, Order::getExpireAt).
                eq(Order::getOrderNumber, orderNumber));
        return Optional.ofNullable(order);
    }

    @Override
    public Optional<Order> findByClientToken(Long userId, String clientToken) {
        if (userId == null || clientToken == null || clientToken.isBlank()) {
            // 缺分片键会把查询广播到全部物理分片，属于调用错误，直接失败而不是静默返回“查不到”
            throw new BusinessException(ResultCode.PARAM_ERROR, "按幂等键查询订单必须携带 userId 与 clientToken");
        }
        Order order = baseMapper.selectOne(new LambdaQueryWrapper<Order>().
                select(Order::getOrderNumber).
                eq(Order::getUserId, userId).
                eq(Order::getClientToken, clientToken));
        return Optional.ofNullable(order).flatMap(found -> findByOrderNumber(found.getOrderNumber()));
    }

    @Override
    public Optional<Order> findLatestByUserId(Long userId) {
        Order order = baseMapper.selectOne(new LambdaQueryWrapper<Order>().
                eq(Order::getUserId, userId).
                orderByDesc(Order::getCreateTime, Order::getId).
                last("LIMIT 1"));
        return attachChildren(order);
    }

    @Override
    public OrderPage pageByUserId(Long userId, Integer status, int page, int size) {
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>().
                eq(Order::getUserId, userId).
                eq(status != null, Order::getStatus, status).
                orderByDesc(Order::getCreateTime, Order::getId);

        Page<Order> pageResult = baseMapper.selectPage(new Page<>(page, size), wrapper);
        List<Order> orders = pageResult.getRecords();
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
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>().
                ge(Order::getCreateTime, from).
                lt(Order::getCreateTime, to).
                and(cursorCreateTime != null, condition -> condition.
                        gt(Order::getCreateTime, cursorCreateTime).
                        or(sameTime -> sameTime.
                                eq(Order::getCreateTime, cursorCreateTime).
                                gt(Order::getOrderNumber, cursorOrderNumber))).
                orderByAsc(Order::getCreateTime, Order::getOrderNumber).
                last("LIMIT " + Math.max(1, limit));
        return baseMapper.selectList(wrapper);
    }

    @Override
    public List<Order> findPaidAfter(LocalDateTime fromPayTime, LocalDateTime afterPayTime,
                                     String afterOrderNumber, int limit) {
        List<Order> orders = baseMapper.selectList(paidPage(fromPayTime, afterPayTime, afterOrderNumber, limit));
        attachChildren(orders);
        return orders;
    }

    @Override
    public List<Order> scanPaid(LocalDateTime fromPayTime, LocalDateTime afterPayTime,
                                String afterOrderNumber, int limit) {
        return baseMapper.selectList(paidPage(fromPayTime, afterPayTime, afterOrderNumber, limit).
                select(Order::getOrderNumber, Order::getPayTime));
    }

    private LambdaQueryWrapper<Order> paidPage(LocalDateTime fromPayTime, LocalDateTime afterPayTime,
                                                String afterOrderNumber, int limit) {
        return new LambdaQueryWrapper<Order>().
                eq(Order::getStatus, OrderStatus.PAID.getCode()).
                ge(fromPayTime != null, Order::getPayTime, fromPayTime).
                and(afterPayTime != null, condition -> condition.
                        gt(Order::getPayTime, afterPayTime).
                        or(sameTime -> sameTime.
                                eq(Order::getPayTime, afterPayTime).
                                gt(Order::getOrderNumber, afterOrderNumber == null ? "" : afterOrderNumber))).
                orderByAsc(Order::getPayTime, Order::getOrderNumber).
                last("LIMIT " + Math.max(1, limit));
    }

    @Override
    public List<Order> loadPaidOrders(List<String> orderNumbers) {
        if (orderNumbers.isEmpty()) {
            return List.of();
        }
        List<Order> orders = baseMapper.selectList(new LambdaQueryWrapper<Order>().
                eq(Order::getStatus, OrderStatus.PAID.getCode()).
                in(Order::getOrderNumber, orderNumbers));
        attachChildren(orders);
        return orders;
    }

    @Override
    public List<String> findExpired(LocalDateTime now, int limit) {
        return baseMapper.findExpired(now, limit);
    }

    @Override
    public boolean cancelExpired(String orderNumber, LocalDateTime now) {
        return baseMapper.cancelExpired(orderNumber, now) > 0;
    }

    @Override
    public boolean cancel(String orderNumber, LocalDateTime cancelTime) {
        return baseMapper.cancelByOrderNumber(orderNumber, cancelTime) > 0;
    }

    @Override
    public boolean markPaid(String orderNumber, LocalDateTime payTime) {
        return baseMapper.payByOrderNumber(orderNumber, payTime) > 0;
    }

    @Override
    public boolean markRefunded(String orderNumber) {
        return baseMapper.refundByOrderNumber(orderNumber) > 0;
    }

    @Override
    public Optional<Order> lockByOrderNumber(String orderNumber) {
        return attachChildren(baseMapper.lockByOrderNumber(orderNumber));
    }

    @Override
    public boolean applyRefund(String orderNumber, int expectedStatus, int newStatus,
                               BigDecimal amount, int ticketCount) {
        return baseMapper.applyRefund(orderNumber, expectedStatus, newStatus, amount, ticketCount) > 0;
    }

    @Override
    public boolean applyChangeSupplement(String orderNumber, BigDecimal amount) {
        return baseMapper.applyChangeSupplement(orderNumber, amount) > 0;
    }

    @Override
    public boolean applyChangeRefund(String orderNumber, BigDecimal amount) {
        return baseMapper.applyChangeRefund(orderNumber, amount) > 0;
    }

    private Optional<Order> attachChildren(Order order) {
        return Optional.ofNullable(order).map(converted -> {
            attachChildren(List.of(converted));
            return converted;
        });
    }

    /** 列表页一次性按订单号批量查明细和购票人，避免逐单查询造成 N+1 */
    private void attachChildren(List<Order> orders) {
        if (orders.isEmpty()) {
            return;
        }
        List<String> orderNumbers = orders.stream().map(Order::getOrderNumber).toList();

        Map<String, List<OrderItem>> itemMap = new HashMap<>();
        for (OrderItem item : orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>().
                in(OrderItem::getOrderNumber, orderNumbers))) {
            itemMap.computeIfAbsent(item.getOrderNumber(), key -> new ArrayList<>()).add(item);
        }

        Map<String, List<OrderTicketUser>> ticketMap = new HashMap<>();
        for (OrderTicketUser ticket : orderTicketUserMapper.selectList(new LambdaQueryWrapper<OrderTicketUser>().
                in(OrderTicketUser::getOrderNumber, orderNumbers))) {
            ticketMap.computeIfAbsent(ticket.getOrderNumber(), key -> new ArrayList<>()).add(ticket);
        }

        for (Order order : orders) {
            order.setItems(itemMap.getOrDefault(order.getOrderNumber(), new ArrayList<>()));
            order.setTickets(ticketMap.getOrDefault(order.getOrderNumber(), new ArrayList<>()));
        }
    }
}
