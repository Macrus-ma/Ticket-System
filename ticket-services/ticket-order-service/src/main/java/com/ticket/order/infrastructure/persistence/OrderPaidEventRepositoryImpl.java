package com.ticket.order.infrastructure.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.order.domain.model.OrderPaidOutboxEvent;
import com.ticket.order.domain.repository.OrderPaidEventRepository;
import com.ticket.order.infrastructure.persistence.mapper.OrderPaidEventMapper;
import com.ticket.order.infrastructure.persistence.po.OrderPaidEventPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public class OrderPaidEventRepositoryImpl implements OrderPaidEventRepository {

    private final OrderPaidEventMapper events;

    public OrderPaidEventRepositoryImpl(OrderPaidEventMapper events) {
        this.events = events;
    }

    @Override
    public void insert(OrderPaidOutboxEvent event) {
        OrderPaidEventPO po = new OrderPaidEventPO();
        po.setId(SnowflakeIdGenerator.getInstance().nextId());
        po.setOrderNumber(event.orderNumber());
        po.setEventId(event.eventId());
        po.setPayload(event.payload());
        po.setRetryCount(event.retryCount());
        po.setNextRetryTime(event.nextRetryTime());
        events.insertIgnore(po);
    }

    @Override
    public List<OrderPaidOutboxEvent> findDue(LocalDateTime now, int limit) {
        return events.selectList(Wrappers.<OrderPaidEventPO>lambdaQuery().
                        eq(OrderPaidEventPO::getStatus, 0).
                        le(OrderPaidEventPO::getNextRetryTime, now).
                        orderByAsc(OrderPaidEventPO::getNextRetryTime).
                        orderByAsc(OrderPaidEventPO::getId).
                        last("LIMIT " + Math.max(1, limit))).
                stream().
                map(po -> new OrderPaidOutboxEvent(po.getOrderNumber(), po.getEventId(), po.getPayload(),
                        po.getRetryCount() == null ? 0 : po.getRetryCount(), po.getNextRetryTime())).
                toList();
    }

    @Override
    public int claim(String orderNumber, String token, LocalDateTime now, LocalDateTime until) {
        return events.claim(orderNumber, token, now, until);
    }

    @Override
    public int markPublished(String orderNumber, String token) {
        return events.markPublished(orderNumber, token);
    }

    @Override
    public int markRetry(String orderNumber, String token, LocalDateTime nextRetryTime, String error) {
        return events.markRetry(orderNumber, token, nextRetryTime, error);
    }
}
