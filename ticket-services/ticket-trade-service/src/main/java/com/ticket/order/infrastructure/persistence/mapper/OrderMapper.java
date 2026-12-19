package com.ticket.order.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.order.infrastructure.persistence.po.OrderPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单主表 Mapper。
 * 状态更新在同一条 UPDATE 中检查原状态并递增版本。
 */
@Mapper
public interface OrderMapper extends BaseMapper<OrderPO> {

    default List<String> findExpired(LocalDateTime now, int limit) {
        return selectObjs(Wrappers.<OrderPO>lambdaQuery().
                select(OrderPO::getOrderNumber).
                eq(OrderPO::getStatus, OrderStatus.NO_PAY.getCode()).
                le(OrderPO::getExpireAt, now).
                orderByAsc(OrderPO::getExpireAt, OrderPO::getOrderNumber).
                last("LIMIT " + limit));
    }

    default int cancelExpired(String orderNumber, LocalDateTime now) {
        return update(cancelOrder(orderNumber, now).
                le(OrderPO::getExpireAt, now));
    }

    default int cancelByOrderNumber(String orderNumber, LocalDateTime cancelTime) {
        return update(cancelOrder(orderNumber, cancelTime));
    }

    default int payByOrderNumber(String orderNumber, LocalDateTime payTime) {
        return update(transition(orderNumber, OrderStatus.NO_PAY, OrderStatus.PAID).
                and(query -> query.isNull(OrderPO::getExpireAt).
                        or().
                        gt(OrderPO::getExpireAt, payTime)).
                set(OrderPO::getPayTime, payTime));
    }

    default int refundByOrderNumber(String orderNumber) {
        return update(transition(orderNumber, OrderStatus.PAID, OrderStatus.REFUNDED));
    }

    /** 订单退款台账更新前加行锁，串行化同一订单的并发按票退款汇总 */
    @Select("SELECT * FROM d_order WHERE order_number = #{orderNumber} AND deleted = 0 FOR UPDATE")
    OrderPO lockByOrderNumber(@Param("orderNumber") String orderNumber);

    /**
     * 原子累加退款金额/张数并按期望状态迁移；CAS 失败由应用层转成状态冲突，
     * 全部票退完时目标状态为 REFUNDED，否则为 PARTIALLY_REFUNDED。
     */
    @Update("""
            UPDATE d_order
               SET status = #{newStatus},
                   refunded_amount = refunded_amount + #{amount},
                   refunded_ticket_count = refunded_ticket_count + #{ticketCount},
                   version = version + 1,
                   update_time = NOW()
             WHERE order_number = #{orderNumber}
               AND status = #{expectedStatus}
               AND refunded_amount + #{amount} <= total_amount + change_supplement_amount - change_refund_amount
               AND deleted = 0
             """)
    int applyRefund(@Param("orderNumber") String orderNumber,
                    @Param("expectedStatus") int expectedStatus,
                    @Param("newStatus") int newStatus,
                    @Param("amount") BigDecimal amount,
                    @Param("ticketCount") int ticketCount);

    @Update("""
            UPDATE d_order
               SET change_supplement_amount = change_supplement_amount + #{amount},
                   version = version + 1,
                   update_time = NOW()
             WHERE order_number = #{orderNumber}
               AND status IN (3, 5)
               AND deleted = 0
            """)
    int applyChangeSupplement(@Param("orderNumber") String orderNumber, @Param("amount") BigDecimal amount);

    @Update("""
            UPDATE d_order
               SET change_refund_amount = change_refund_amount + #{amount},
                   version = version + 1,
                   update_time = NOW()
             WHERE order_number = #{orderNumber}
               AND status IN (3, 5)
               AND change_refund_amount + #{amount} <= total_amount + change_supplement_amount - refunded_amount
               AND deleted = 0
            """)
    int applyChangeRefund(@Param("orderNumber") String orderNumber, @Param("amount") BigDecimal amount);

    private LambdaUpdateWrapper<OrderPO> cancelOrder(String orderNumber, LocalDateTime cancelTime) {
        return transition(orderNumber, OrderStatus.NO_PAY, OrderStatus.CANCEL).
                set(OrderPO::getCancelTime, cancelTime);
    }

    private LambdaUpdateWrapper<OrderPO> transition(String orderNumber, OrderStatus expected, OrderStatus target) {
        return Wrappers.<OrderPO>lambdaUpdate().
                eq(OrderPO::getOrderNumber, orderNumber).
                eq(OrderPO::getStatus, expected.getCode()).
                set(OrderPO::getStatus, target.getCode()).
                setIncrBy(OrderPO::getVersion, 1);
    }
}
