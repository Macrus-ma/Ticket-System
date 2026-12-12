package com.ticket.order.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderPage;
import com.ticket.order.domain.model.OrderTicketUser;
import com.ticket.order.domain.repository.OrderRepository;
import com.ticket.order.infrastructure.persistence.mapper.OrderItemMapper;
import com.ticket.order.infrastructure.persistence.mapper.OrderMapper;
import com.ticket.order.infrastructure.persistence.mapper.OrderTicketUserMapper;
import com.ticket.order.infrastructure.persistence.po.OrderItemPO;
import com.ticket.order.infrastructure.persistence.po.OrderPO;
import com.ticket.order.infrastructure.persistence.po.OrderTicketUserPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 订单仓储实现。PO 与领域模型在这里转换，领域层不感知 MyBatis-Plus。
 */
@Repository
public class OrderRepositoryImpl implements OrderRepository {

    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;

    public OrderRepositoryImpl(OrderMapper orderMapper,
                               OrderItemMapper orderItemMapper,
                               OrderTicketUserMapper orderTicketUserMapper) {
        this.orderMapper = orderMapper;
        this.orderItemMapper = orderItemMapper;
        this.orderTicketUserMapper = orderTicketUserMapper;
    }

    @Override
    public void save(Order order) {
        long orderId = SnowflakeIdGenerator.getInstance().nextId();

        OrderPO orderPO = new OrderPO();
        orderPO.setId(orderId);
        orderPO.setOrderNumber(order.getOrderNumber());
        orderPO.setClientToken(order.getClientToken());
        orderPO.setUserId(order.getUserId());
        orderPO.setProgramId(order.getProgramId());
        orderPO.setProgramTitle(order.getProgramTitle());
        orderPO.setVenueName(order.getVenueName());
        orderPO.setShowTimeId(order.getShowTimeId());
        orderPO.setShowTime(order.getShowTime());
        orderPO.setExpireAt(order.getExpireAt());
        orderPO.setTotalAmount(order.getTotalAmount());
        orderPO.setStatus(order.getStatus().getCode());
        orderPO.setVersion(0);
        orderMapper.insert(orderPO);

        for (OrderItem item : order.getItems()) {
            OrderItemPO itemPO = new OrderItemPO();
            itemPO.setId(SnowflakeIdGenerator.getInstance().nextId());
            itemPO.setOrderId(orderId);
            itemPO.setOrderNumber(order.getOrderNumber());
            itemPO.setCategoryId(item.getCategoryId());
            itemPO.setCategoryName(item.getCategoryName());
            itemPO.setPrice(item.getPrice());
            itemPO.setQuantity(item.getQuantity());
            orderItemMapper.insert(itemPO);
        }

        for (OrderTicketUser ticket : order.getTickets()) {
            OrderTicketUserPO ticketPO = new OrderTicketUserPO();
            ticketPO.setId(SnowflakeIdGenerator.getInstance().nextId());
            ticketPO.setOrderId(orderId);
            ticketPO.setOrderNumber(order.getOrderNumber());
            ticketPO.setTicketUserId(ticket.getTicketUserId());
            ticketPO.setName(ticket.getName());
            ticketPO.setIdNumber(ticket.getIdNumber());
            ticketPO.setSeatInfo(ticket.getSeatInfo());
            orderTicketUserMapper.insert(ticketPO);
        }
    }

    @Override
    public Order findByOrderNumber(String orderNumber) {
        OrderPO po = orderMapper.selectOne(new LambdaQueryWrapper<OrderPO>()
                .eq(OrderPO::getOrderNumber, orderNumber));
        return po == null ? null : toDomain(po, true);
    }

    @Override
    public Order findByClientToken(Long userId, String clientToken) {
        if (clientToken == null || clientToken.isBlank() || userId == null) {
            return null;
        }
        OrderPO po = orderMapper.selectOne(new LambdaQueryWrapper<OrderPO>()
                .eq(OrderPO::getUserId, userId)
                .eq(OrderPO::getClientToken, clientToken));
        return po == null ? null : toDomain(po, true);
    }

    @Override
    public Order findLatestByUserId(Long userId) {
        OrderPO po = orderMapper.selectOne(new LambdaQueryWrapper<OrderPO>()
                .eq(OrderPO::getUserId, userId)
                .orderByDesc(OrderPO::getCreateTime)
                .last("LIMIT 1"));
        return po == null ? null : toDomain(po, true);
    }

    @Override
    public OrderPage pageByUserId(Long userId, Integer status, int page, int size) {
        LambdaQueryWrapper<OrderPO> wrapper = new LambdaQueryWrapper<OrderPO>()
                .eq(OrderPO::getUserId, userId);
        if (status != null) {
            wrapper.eq(OrderPO::getStatus, status);
        }
        wrapper.orderByDesc(OrderPO::getCreateTime);

        Page<OrderPO> pageResult = orderMapper.selectPage(new Page<>(page, size), wrapper);
        List<Order> orders = new ArrayList<>(pageResult.getRecords().size());
        for (OrderPO po : pageResult.getRecords()) {
            orders.add(toDomain(po, false));
        }
        attachChildren(orders);
        return new OrderPage(orders, pageResult.getTotal());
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
        LambdaQueryWrapper<OrderPO> wrapper = new LambdaQueryWrapper<OrderPO>()
                .ge(OrderPO::getCreateTime, from)
                .lt(OrderPO::getCreateTime, to);
        if (cursorCreateTime != null) {
            wrapper.and(condition -> condition
                    .gt(OrderPO::getCreateTime, cursorCreateTime)
                    .or(sameTime -> sameTime
                            .eq(OrderPO::getCreateTime, cursorCreateTime)
                            .gt(OrderPO::getOrderNumber, cursorOrderNumber)));
        }
        wrapper.orderByAsc(OrderPO::getCreateTime)
                .orderByAsc(OrderPO::getOrderNumber)
                .last("LIMIT " + Math.max(1, limit));

        List<Order> orders = new ArrayList<>();
        for (OrderPO po : orderMapper.selectList(wrapper)) {
            orders.add(toDomain(po, false));
        }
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

    private Order toDomain(OrderPO po, boolean withChildren) {
        Order order = new Order();
        order.setOrderNumber(po.getOrderNumber());
        order.setClientToken(po.getClientToken());
        order.setUserId(po.getUserId());
        order.setProgramId(po.getProgramId());
        order.setProgramTitle(po.getProgramTitle());
        order.setVenueName(po.getVenueName());
        order.setShowTimeId(po.getShowTimeId());
        order.setShowTime(po.getShowTime());
        order.setExpireAt(po.getExpireAt());
        order.setTotalAmount(po.getTotalAmount());
        order.setStatus(OrderStatus.of(po.getStatus()));
        order.setPayTime(po.getPayTime());
        order.setCancelTime(po.getCancelTime());
        order.setCreateTime(po.getCreateTime());
        if (withChildren) {
            attachChildren(List.of(order));
        }
        return order;
    }

    /** 列表页一次性按订单号批量查明细和购票人，避免逐单查询造成 N+1 */
    private void attachChildren(List<Order> orders) {
        if (orders.isEmpty()) {
            return;
        }
        List<String> orderNumbers = orders.stream().map(Order::getOrderNumber).toList();

        Map<String, List<OrderItem>> itemMap = new HashMap<>();
        for (OrderItemPO po : orderItemMapper.selectList(new LambdaQueryWrapper<OrderItemPO>()
                .in(OrderItemPO::getOrderNumber, orderNumbers))) {
            itemMap.computeIfAbsent(po.getOrderNumber(), key -> new ArrayList<>())
                    .add(new OrderItem(po.getCategoryId(), po.getCategoryName(), po.getPrice(), po.getQuantity()));
        }

        Map<String, List<OrderTicketUser>> ticketMap = new HashMap<>();
        for (OrderTicketUserPO po : orderTicketUserMapper.selectList(new LambdaQueryWrapper<OrderTicketUserPO>()
                .in(OrderTicketUserPO::getOrderNumber, orderNumbers))) {
            ticketMap.computeIfAbsent(po.getOrderNumber(), key -> new ArrayList<>())
                    .add(new OrderTicketUser(po.getTicketUserId(), po.getName(), po.getIdNumber(), po.getSeatInfo()));
        }

        for (Order order : orders) {
            order.setItems(itemMap.getOrDefault(order.getOrderNumber(), new ArrayList<>()));
            order.setTickets(ticketMap.getOrDefault(order.getOrderNumber(), new ArrayList<>()));
        }
    }
}
