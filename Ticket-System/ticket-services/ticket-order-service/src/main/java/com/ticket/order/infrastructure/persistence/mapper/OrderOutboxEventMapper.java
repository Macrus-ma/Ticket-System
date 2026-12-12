package com.ticket.order.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.order.domain.model.OutboxStatus;
import com.ticket.order.infrastructure.persistence.po.OrderOutboxEventPO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDateTime;

/**
 * 下单事件发件箱 Mapper。
 * 仅更新待投递或已投递的事件，避免重投覆盖消费确认和死信处理结果。
 */
@Mapper
public interface OrderOutboxEventMapper extends BaseMapper<OrderOutboxEventPO> {

    default int markSent(String orderNumber, LocalDateTime nextRetryTime) {
        return update(activeEvent(orderNumber)
                .set(OrderOutboxEventPO::getStatus, OutboxStatus.SENT.getCode())
                .set(OrderOutboxEventPO::getNextRetryTime, nextRetryTime));
    }

    default int markRetry(String orderNumber, LocalDateTime nextRetryTime, String error) {
        return update(activeEvent(orderNumber)
                .setIncrBy(OrderOutboxEventPO::getRetryCount, 1)
                .set(OrderOutboxEventPO::getNextRetryTime, nextRetryTime)
                .set(OrderOutboxEventPO::getLastError, error));
    }

    default int markConsumed(String orderNumber) {
        return update(activeEvent(orderNumber)
                .set(OrderOutboxEventPO::getStatus, OutboxStatus.CONSUMED.getCode()));
    }

    default int markDead(String orderNumber, String error) {
        return update(activeEvent(orderNumber)
                .set(OrderOutboxEventPO::getStatus, OutboxStatus.DEAD.getCode())
                .set(OrderOutboxEventPO::getLastError, error));
    }

    private LambdaUpdateWrapper<OrderOutboxEventPO> activeEvent(String orderNumber) {
        return Wrappers.<OrderOutboxEventPO>lambdaUpdate()
                .eq(OrderOutboxEventPO::getOrderNumber, orderNumber)
                .in(OrderOutboxEventPO::getStatus, OutboxStatus.PENDING.getCode(), OutboxStatus.SENT.getCode())
                .setSql("update_time = NOW()");
    }
}
