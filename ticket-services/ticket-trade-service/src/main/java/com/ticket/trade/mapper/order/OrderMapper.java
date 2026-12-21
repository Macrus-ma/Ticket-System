package com.ticket.trade.mapper.order;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.trade.entity.order.Order;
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
public interface OrderMapper extends BaseMapper<Order> {

    default List<String> findExpired(LocalDateTime now, int limit) {
        return selectObjs(Wrappers.<Order>lambdaQuery().
                select(Order::getOrderNumber).
                eq(Order::getStatus, OrderStatus.NO_PAY.getCode()).
                le(Order::getExpireAt, now).
                orderByAsc(Order::getExpireAt, Order::getOrderNumber).
                last("LIMIT " + limit));
    }

    default int cancelExpired(String orderNumber, LocalDateTime now) {
        return update(cancelOrder(orderNumber, now).
                le(Order::getExpireAt, now));
    }

    default int cancelByOrderNumber(String orderNumber, LocalDateTime cancelTime) {
        return update(cancelOrder(orderNumber, cancelTime));
    }

    default int payByOrderNumber(String orderNumber, LocalDateTime payTime) {
        return update(transition(orderNumber, OrderStatus.NO_PAY, OrderStatus.PAID).
                and(query -> query.isNull(Order::getExpireAt).
                        or().
                        gt(Order::getExpireAt, payTime)).
                set(Order::getPayTime, payTime).
                set(Order::getIssueNextAttemptAt, LocalDateTime.now()));
    }

    default int refundByOrderNumber(String orderNumber) {
        return update(transition(orderNumber, OrderStatus.PAID, OrderStatus.REFUNDED).
                set(Order::getIssueNextAttemptAt, null));
    }

    default List<String> findDueIssues(LocalDateTime now, int limit) {
        return selectObjs(Wrappers.<Order>lambdaQuery().
                select(Order::getOrderNumber).
                eq(Order::getStatus, OrderStatus.PAID.getCode()).
                le(Order::getIssueNextAttemptAt, now).
                orderByAsc(Order::getIssueNextAttemptAt, Order::getOrderNumber).
                last("LIMIT " + limit));
    }

    default boolean claimIssue(String number, LocalDateTime now, LocalDateTime leaseUntil) {
        return update(Wrappers.<Order>lambdaUpdate().
                eq(Order::getOrderNumber, number).
                eq(Order::getStatus, OrderStatus.PAID.getCode()).
                le(Order::getIssueNextAttemptAt, now).
                set(Order::getIssueNextAttemptAt, leaseUntil)) == 1;
    }

    /** 只有票已完整提交后才确认任务。旧认领不能覆盖新的租约。 */
    default int acknowledgeIssue(String number, LocalDateTime leaseUntil) {
        return update(Wrappers.<Order>lambdaUpdate().
                eq(Order::getOrderNumber, number).
                eq(Order::getIssueNextAttemptAt, leaseUntil).
                set(Order::getIssueNextAttemptAt, null));
    }

    /** 订单退款台账更新前加行锁，串行化同一订单的并发按票退款汇总 */
    @Select("SELECT * FROM d_order WHERE order_number = #{orderNumber} AND deleted = 0 FOR UPDATE")
    Order lockByOrderNumber(@Param("orderNumber") String orderNumber);

    /**
     * 原子累加退款金额/张数并按期望状态迁移；CAS 失败由应用层转成状态冲突，
     * 全部票退完时目标状态为 REFUNDED，否则为 PARTIALLY_REFUNDED。
     */
    @Update("""
            UPDATE d_order
               SET status = #{newStatus},
                   issue_next_attempt_at = NULL,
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
    int applyChangeSupplement(@Param("orderNumber") String orderNumber,
                              @Param("amount") BigDecimal amount);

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
    int applyChangeRefund(@Param("orderNumber") String orderNumber,
                          @Param("amount") BigDecimal amount);

    private LambdaUpdateWrapper<Order> cancelOrder(String orderNumber, LocalDateTime cancelTime) {
        return transition(orderNumber, OrderStatus.NO_PAY, OrderStatus.CANCEL).
                set(Order::getCancelTime, cancelTime);
    }

    private LambdaUpdateWrapper<Order> transition(String orderNumber, OrderStatus expected, OrderStatus target) {
        return Wrappers.<Order>lambdaUpdate().
                eq(Order::getOrderNumber, orderNumber).
                eq(Order::getStatus, expected.getCode()).
                set(Order::getStatus, target.getCode()).
                setIncrBy(Order::getVersion, 1);
    }
}
