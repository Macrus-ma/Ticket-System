package com.ticket.order.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.order.infrastructure.persistence.po.OrderPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 订单主表 Mapper。
 * 状态更新写成带 WHERE status = 期望值 的 CAS SQL，重复回调或并发取消不会产生副作用。
 */
@Mapper
public interface OrderMapper extends BaseMapper<OrderPO> {

    @Update("UPDATE d_order SET status = 2, cancel_time = #{cancelTime}, version = version + 1, update_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status = 1 AND deleted = 0")
    int cancelByOrderNumber(@Param("orderNumber") String orderNumber, @Param("cancelTime") LocalDateTime cancelTime);

    @Update("UPDATE d_order SET status = 3, pay_time = #{payTime}, version = version + 1, update_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status = 1 AND deleted = 0")
    int payByOrderNumber(@Param("orderNumber") String orderNumber, @Param("payTime") LocalDateTime payTime);

    @Update("UPDATE d_order SET status = 4, version = version + 1, update_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status = 3 AND deleted = 0")
    int refundByOrderNumber(@Param("orderNumber") String orderNumber);
}
