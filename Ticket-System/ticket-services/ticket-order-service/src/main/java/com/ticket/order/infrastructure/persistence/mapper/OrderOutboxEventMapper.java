package com.ticket.order.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.order.infrastructure.persistence.po.OrderOutboxEventPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 下单事件发件箱 Mapper。
 * <p>状态流转全部使用带 {@code status IN (0, 1)} 条件的 CAS SQL：重投任务与消费确认、
 * 死信补偿并发执行时，后到的一方会更新 0 行，不会把已终态的事件拉回中间态。</p>
 */
@Mapper
public interface OrderOutboxEventMapper extends BaseMapper<OrderOutboxEventPO> {

    @Update("UPDATE d_order_event SET status = 1, next_retry_time = #{nextRetryTime}, update_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status IN (0, 1) AND deleted = 0")
    int markSent(@Param("orderNumber") String orderNumber,
                 @Param("nextRetryTime") LocalDateTime nextRetryTime);

    @Update("UPDATE d_order_event SET retry_count = retry_count + 1, next_retry_time = #{nextRetryTime}, "
            + "last_error = #{error}, update_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status IN (0, 1) AND deleted = 0")
    int markRetry(@Param("orderNumber") String orderNumber,
                  @Param("nextRetryTime") LocalDateTime nextRetryTime,
                  @Param("error") String error);

    @Update("UPDATE d_order_event SET status = 2, update_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status IN (0, 1) AND deleted = 0")
    int markConsumed(@Param("orderNumber") String orderNumber);

    @Update("UPDATE d_order_event SET status = 3, last_error = #{error}, update_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status IN (0, 1) AND deleted = 0")
    int markDead(@Param("orderNumber") String orderNumber, @Param("error") String error);
}
