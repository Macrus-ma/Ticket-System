package com.ticket.order.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.order.infrastructure.persistence.po.OrderPO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单主表 Mapper。
 * 状态更新在同一条 UPDATE 中检查原状态并递增版本。
 */
@Mapper
public interface OrderMapper extends BaseMapper<OrderPO> {

    default List<String> findExpired(LocalDateTime now, int limit) {
        return selectObjs(Wrappers.<OrderPO>lambdaQuery()
                .select(OrderPO::getOrderNumber)
                .eq(OrderPO::getStatus, OrderStatus.NO_PAY.getCode())
                .le(OrderPO::getExpireAt, now)
                .orderByAsc(OrderPO::getExpireAt, OrderPO::getOrderNumber)
                .last("LIMIT " + limit));
    }

    default int cancelExpired(String orderNumber, LocalDateTime now) {
        return update(cancelOrder(orderNumber, now)
                .le(OrderPO::getExpireAt, now));
    }

    default int cancelByOrderNumber(String orderNumber, LocalDateTime cancelTime) {
        return update(cancelOrder(orderNumber, cancelTime));
    }

    default int payByOrderNumber(String orderNumber, LocalDateTime payTime) {
        return update(transition(orderNumber, OrderStatus.NO_PAY, OrderStatus.PAID)
                .and(query -> query.isNull(OrderPO::getExpireAt)
                        .or()
                        .ge(OrderPO::getExpireAt, payTime))
                .set(OrderPO::getPayTime, payTime));
    }

    default int refundByOrderNumber(String orderNumber) {
        return update(transition(orderNumber, OrderStatus.PAID, OrderStatus.REFUNDED));
    }

    private LambdaUpdateWrapper<OrderPO> cancelOrder(String orderNumber, LocalDateTime cancelTime) {
        return transition(orderNumber, OrderStatus.NO_PAY, OrderStatus.CANCEL)
                .set(OrderPO::getCancelTime, cancelTime);
    }

    private LambdaUpdateWrapper<OrderPO> transition(String orderNumber, OrderStatus expected, OrderStatus target) {
        return Wrappers.<OrderPO>lambdaUpdate()
                .eq(OrderPO::getOrderNumber, orderNumber)
                .eq(OrderPO::getStatus, expected.getCode())
                .set(OrderPO::getStatus, target.getCode())
                .setIncrBy(OrderPO::getVersion, 1);
    }
}
