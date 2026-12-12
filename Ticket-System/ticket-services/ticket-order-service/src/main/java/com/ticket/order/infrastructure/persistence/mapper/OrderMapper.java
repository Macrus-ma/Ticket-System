package com.ticket.order.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.order.infrastructure.persistence.po.OrderPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单主表 Mapper。
 * 状态更新写成带 WHERE status = 期望值 的 CAS SQL，重复回调或并发取消不会产生副作用。
 */
@Mapper
public interface OrderMapper extends BaseMapper<OrderPO> {

    @Select("""
            SELECT order_number FROM d_order
            WHERE status = 1 AND deleted = 0 AND expire_at <= #{now}
            ORDER BY expire_at, order_number LIMIT #{limit}
            """)
    List<String> findExpired(@Param("now") LocalDateTime now, @Param("limit") int limit);

    @Update("""
            UPDATE d_order SET status = 2, cancel_time = #{now}, version = version + 1, update_time = NOW()
            WHERE order_number = #{orderNumber} AND status = 1 AND deleted = 0 AND expire_at <= #{now}
            """)
    int cancelExpired(@Param("orderNumber") String orderNumber, @Param("now") LocalDateTime now);

    @Update("UPDATE d_order SET status = 2, cancel_time = #{cancelTime}, version = version + 1, update_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status = 1 AND deleted = 0")
    int cancelByOrderNumber(@Param("orderNumber") String orderNumber, @Param("cancelTime") LocalDateTime cancelTime);

    @Update("UPDATE d_order SET status = 3, pay_time = #{payTime}, version = version + 1, update_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status = 1 AND deleted = 0 "
            + "AND (expire_at IS NULL OR expire_at >= #{payTime})")
    int payByOrderNumber(@Param("orderNumber") String orderNumber, @Param("payTime") LocalDateTime payTime);

    @Update("UPDATE d_order SET status = 4, version = version + 1, update_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status = 3 AND deleted = 0")
    int refundByOrderNumber(@Param("orderNumber") String orderNumber);
}
