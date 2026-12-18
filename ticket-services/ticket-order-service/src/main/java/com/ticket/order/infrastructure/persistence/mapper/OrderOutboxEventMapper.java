package com.ticket.order.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.order.domain.model.OutboxStatus;
import com.ticket.order.infrastructure.persistence.po.OrderOutboxEventPO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDateTime;
import java.util.Collection;

/**
 * 下单事件发件箱 Mapper。
 * 仅更新待投递或已投递的事件，避免重投覆盖消费确认和死信处理结果。
 */
@Mapper
public interface OrderOutboxEventMapper extends BaseMapper<OrderOutboxEventPO> {

    default int claim(String orderNumber, String token, LocalDateTime now, LocalDateTime until) {
        return update(activeEvent(orderNumber).
                le(OrderOutboxEventPO::getNextRetryTime, now).
                set(OrderOutboxEventPO::getClaimToken, token).
                set(OrderOutboxEventPO::getNextRetryTime, until));
    }

    default int markSent(String orderNumber, String token, LocalDateTime nextRetryTime) {
        return update(activeEvent(orderNumber).
                eq(OrderOutboxEventPO::getClaimToken, token).
                set(OrderOutboxEventPO::getClaimToken, null).
                set(OrderOutboxEventPO::getStatus, OutboxStatus.SENT.getCode()).
                set(OrderOutboxEventPO::getNextRetryTime, nextRetryTime));
    }

    default int markRetry(String orderNumber, String token, LocalDateTime nextRetryTime, String error) {
        return update(activeEvent(orderNumber).
                eq(OrderOutboxEventPO::getClaimToken, token).
                set(OrderOutboxEventPO::getClaimToken, null).
                setIncrBy(OrderOutboxEventPO::getRetryCount, 1).
                set(OrderOutboxEventPO::getNextRetryTime, nextRetryTime).
                set(OrderOutboxEventPO::getLastError, error));
    }

    default int markConsumed(String orderNumber) {
        return update(activeEvent(orderNumber).
                set(OrderOutboxEventPO::getClaimToken, null).
                set(OrderOutboxEventPO::getStatus, OutboxStatus.CONSUMED.getCode()));
    }

    default int markConsumedBatch(Collection<String> orderNumbers) {
        return update(Wrappers.<OrderOutboxEventPO>lambdaUpdate().
                in(OrderOutboxEventPO::getOrderNumber, orderNumbers).
                in(OrderOutboxEventPO::getStatus, OutboxStatus.PENDING.getCode(),
                        OutboxStatus.SENT.getCode(), OutboxStatus.LOCAL_PENDING.getCode()).
                set(OrderOutboxEventPO::getClaimToken, null).
                set(OrderOutboxEventPO::getStatus, OutboxStatus.CONSUMED.getCode()).
                setSql("update_time = NOW()"));
    }

    default int markDead(String orderNumber, String token, String error) {
        return update(activeEvent(orderNumber).
                eq(token != null, OrderOutboxEventPO::getClaimToken, token).
                set(OrderOutboxEventPO::getClaimToken, null).
                set(OrderOutboxEventPO::getStatus, OutboxStatus.DEAD.getCode()).
                set(OrderOutboxEventPO::getLastError, error));
    }

    private LambdaUpdateWrapper<OrderOutboxEventPO> activeEvent(String orderNumber) {
        return Wrappers.<OrderOutboxEventPO>lambdaUpdate().
                eq(OrderOutboxEventPO::getOrderNumber, orderNumber).
                in(OrderOutboxEventPO::getStatus, OutboxStatus.PENDING.getCode(), OutboxStatus.SENT.getCode(),
                        OutboxStatus.LOCAL_PENDING.getCode()).
                setSql("update_time = NOW()");
    }
}
