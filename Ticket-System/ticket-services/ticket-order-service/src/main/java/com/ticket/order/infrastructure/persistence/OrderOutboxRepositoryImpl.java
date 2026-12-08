package com.ticket.order.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.order.domain.model.OrderOutboxEvent;
import com.ticket.order.domain.model.OutboxStatus;
import com.ticket.order.domain.repository.OrderOutboxRepository;
import com.ticket.order.infrastructure.persistence.mapper.OrderOutboxEventMapper;
import com.ticket.order.infrastructure.persistence.po.OrderOutboxEventPO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 发件箱仓储实现。
 * <p>
 * 写事件用唯一索引兜住重复（同一订单号只允许一行）；
 * 巡检查询不带分片键，ShardingSphere 会广播到 8 个分片再归并，属运维类查询，已用 LIMIT 限流。
 * </p>
 */
@Repository
public class OrderOutboxRepositoryImpl implements OrderOutboxRepository {

    private static final Logger log = LoggerFactory.getLogger(OrderOutboxRepositoryImpl.class);

    /** last_error 字段长度上限 500，留出余量截断，避免异常信息过长导致更新失败 */
    private static final int MAX_ERROR_LENGTH = 480;

    /** 单次巡检最多捞取的事件数，防止一次扫太多拖长任务 */
    private static final int MAX_SCAN_LIMIT = 500;

    private final OrderOutboxEventMapper outboxEventMapper;

    public OrderOutboxRepositoryImpl(OrderOutboxEventMapper outboxEventMapper) {
        this.outboxEventMapper = outboxEventMapper;
    }

    @Override
    public void save(OrderOutboxEvent event) {
        OrderOutboxEventPO po = new OrderOutboxEventPO();
        po.setId(SnowflakeIdGenerator.getInstance().nextId());
        po.setOrderNumber(event.orderNumber());
        po.setEventId(event.eventId());
        po.setPayload(event.payload());
        po.setStatus(event.status().getCode());
        po.setRetryCount(event.retryCount());
        po.setNextRetryTime(event.nextRetryTime());
        po.setLastError(event.lastError());
        try {
            outboxEventMapper.insert(po);
        } catch (DuplicateKeyException e) {
            // 同一订单重复写入：首条记录已经在库，直接复用，避免把状态覆盖回待投递
            log.debug("发件箱已有同一订单号的事件，忽略重复写入 orderNumber={}", event.orderNumber());
        }
    }

    @Override
    public OrderOutboxEvent findByOrderNumber(String orderNumber) {
        OrderOutboxEventPO po = outboxEventMapper.selectOne(new LambdaQueryWrapper<OrderOutboxEventPO>()
                .eq(OrderOutboxEventPO::getOrderNumber, orderNumber));
        return po == null ? null : toDomain(po);
    }

    @Override
    public boolean markSent(String orderNumber, LocalDateTime nextRetryTime) {
        return outboxEventMapper.markSent(orderNumber, nextRetryTime) > 0;
    }

    @Override
    public boolean markRetry(String orderNumber, LocalDateTime nextRetryTime, String error) {
        return outboxEventMapper.markRetry(orderNumber, nextRetryTime, abbreviate(error)) > 0;
    }

    @Override
    public boolean markConsumed(String orderNumber) {
        return outboxEventMapper.markConsumed(orderNumber) > 0;
    }

    @Override
    public boolean markDead(String orderNumber, String error) {
        return outboxEventMapper.markDead(orderNumber, abbreviate(error)) > 0;
    }

    @Override
    public List<OrderOutboxEvent> findDue(LocalDateTime now, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, MAX_SCAN_LIMIT));
        List<OrderOutboxEventPO> rows = outboxEventMapper.selectList(new LambdaQueryWrapper<OrderOutboxEventPO>()
                .in(OrderOutboxEventPO::getStatus, OutboxStatus.PENDING.getCode(), OutboxStatus.SENT.getCode())
                .le(OrderOutboxEventPO::getNextRetryTime, now)
                .orderByAsc(OrderOutboxEventPO::getNextRetryTime)
                .last("LIMIT " + safeLimit));
        List<OrderOutboxEvent> events = new ArrayList<>(rows.size());
        for (OrderOutboxEventPO row : rows) {
            events.add(toDomain(row));
        }
        return events;
    }

    private OrderOutboxEvent toDomain(OrderOutboxEventPO po) {
        return new OrderOutboxEvent(
                po.getOrderNumber(),
                po.getEventId(),
                po.getPayload(),
                OutboxStatus.of(po.getStatus() == null ? OutboxStatus.PENDING.getCode() : po.getStatus()),
                po.getRetryCount() == null ? 0 : po.getRetryCount(),
                po.getNextRetryTime(),
                po.getCreateTime(),
                po.getLastError());
    }

    private String abbreviate(String error) {
        if (error == null || error.isBlank()) {
            return null;
        }
        return error.length() <= MAX_ERROR_LENGTH ? error : error.substring(0, MAX_ERROR_LENGTH);
    }
}
