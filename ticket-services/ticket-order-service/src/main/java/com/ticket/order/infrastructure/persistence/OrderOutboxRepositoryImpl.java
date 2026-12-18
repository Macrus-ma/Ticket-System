package com.ticket.order.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.order.domain.model.OrderOutboxEvent;
import com.ticket.order.domain.model.OutboxStatus;
import com.ticket.order.domain.repository.OrderOutboxRepository;
import com.ticket.order.infrastructure.persistence.converter.OrderOutboxEventConverter;
import com.ticket.order.infrastructure.persistence.mapper.OrderOutboxEventMapper;
import com.ticket.order.infrastructure.persistence.po.OrderOutboxEventPO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
    private final OrderOutboxEventConverter orderOutboxEventConverter;

    public OrderOutboxRepositoryImpl(OrderOutboxEventMapper outboxEventMapper, OrderOutboxEventConverter orderOutboxEventConverter) {
        this.outboxEventMapper = outboxEventMapper;
        this.orderOutboxEventConverter = orderOutboxEventConverter;
    }

    @Override
    public void save(OrderOutboxEvent event) {
        OrderOutboxEventPO po = orderOutboxEventConverter.toPO(event);
        po.setId(SnowflakeIdGenerator.getInstance().nextId());
        try {
            outboxEventMapper.insert(po);
        } catch (DuplicateKeyException e) {
            // 同一订单重复写入：首条记录已经在库，直接复用，避免把状态覆盖回待投递
            log.debug("发件箱已有同一订单号的事件，忽略重复写入 orderNumber={}", event.orderNumber());
        }
    }

    @Override
    public Optional<OrderOutboxEvent> findByOrderNumber(String orderNumber) {
        OrderOutboxEventPO po = outboxEventMapper.selectOne(new LambdaQueryWrapper<OrderOutboxEventPO>().
                eq(OrderOutboxEventPO::getOrderNumber, orderNumber));
        return Optional.ofNullable(orderOutboxEventConverter.toDomain(po));
    }

    @Override
    public boolean claim(String orderNumber, String token, LocalDateTime now, LocalDateTime until) {
        return outboxEventMapper.claim(orderNumber, token, now, until) > 0;
    }

    @Override
    public boolean markSent(String orderNumber, String token, LocalDateTime nextRetryTime) {
        return outboxEventMapper.markSent(orderNumber, token, nextRetryTime) > 0;
    }

    @Override
    public boolean markRetry(String orderNumber, String token, LocalDateTime nextRetryTime, String error) {
        return outboxEventMapper.markRetry(orderNumber, token, nextRetryTime, abbreviate(error)) > 0;
    }

    @Override
    public boolean markConsumed(String orderNumber) {
        return outboxEventMapper.markConsumed(orderNumber) > 0;
    }

    @Override
    public void markConsumedBatch(List<String> orderNumbers) {
        if (orderNumbers == null || orderNumbers.isEmpty()) {
            return;
        }
        try {
            outboxEventMapper.markConsumedBatch(orderNumbers);
        } catch (RuntimeException e) {
            log.warn("批量确认发件箱事件失败，逐条降级确认 count={}", orderNumbers.size(), e);
            for (String orderNumber : orderNumbers) {
                markConsumed(orderNumber);
            }
        }
    }

    @Override
    public boolean markDead(String orderNumber, String token, String error) {
        return outboxEventMapper.markDead(orderNumber, token, abbreviate(error)) > 0;
    }

    @Override
    public List<OrderOutboxEvent> findDue(LocalDateTime now, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, MAX_SCAN_LIMIT));
        List<OrderOutboxEventPO> rows = outboxEventMapper.selectList(new LambdaQueryWrapper<OrderOutboxEventPO>().
                in(OrderOutboxEventPO::getStatus, OutboxStatus.PENDING.getCode(), OutboxStatus.SENT.getCode(),
                        OutboxStatus.LOCAL_PENDING.getCode()).
                le(OrderOutboxEventPO::getNextRetryTime, now).
                orderByAsc(OrderOutboxEventPO::getNextRetryTime).
                last("LIMIT " + safeLimit));
        List<OrderOutboxEvent> events = new ArrayList<>(rows.size());
        for (OrderOutboxEventPO row : rows) {
            events.add(orderOutboxEventConverter.toDomain(row));
        }
        return events;
    }

    /**
     * 归一化并截断错误信息：空错误信息写空串而不是 NULL，
     * 避免 last_error 同时存在 NULL 与空串两种“无信息”表达；超长截断防止超过列宽导致写入失败。
     */
    private String abbreviate(String error) {
        String normalized = error == null ? "" : error;
        return normalized.length() <= MAX_ERROR_LENGTH ? normalized : normalized.substring(0, MAX_ERROR_LENGTH);
    }
}
