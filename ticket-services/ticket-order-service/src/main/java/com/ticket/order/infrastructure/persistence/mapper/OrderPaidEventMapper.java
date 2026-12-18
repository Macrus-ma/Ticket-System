package com.ticket.order.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.order.infrastructure.persistence.po.OrderPaidEventPO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface OrderPaidEventMapper extends BaseMapper<OrderPaidEventPO> {

    @Insert("""
            INSERT IGNORE INTO d_order_paid_event
                (id, order_number, event_id, payload, status, retry_count, next_retry_time,
                 last_error, claim_token, create_time, update_time, deleted)
            VALUES (#{id}, #{orderNumber}, #{eventId}, #{payload}, 0, #{retryCount}, #{nextRetryTime},
                    NULL, NULL, NOW(), NOW(), 0)
            """)
    int insertIgnore(OrderPaidEventPO event);

    @Update("""
            UPDATE d_order_paid_event
            SET claim_token = #{token}, next_retry_time = #{until}, update_time = NOW()
            WHERE order_number = #{orderNumber} AND status = 0 AND next_retry_time <= #{now} AND deleted = 0
            """)
    int claim(@Param("orderNumber") String orderNumber, @Param("token") String token,
              @Param("now") LocalDateTime now, @Param("until") LocalDateTime until);

    @Update("""
            UPDATE d_order_paid_event
            SET status = 1, claim_token = NULL, last_error = NULL, update_time = NOW()
            WHERE order_number = #{orderNumber} AND claim_token = #{token} AND status = 0 AND deleted = 0
            """)
    int markPublished(@Param("orderNumber") String orderNumber, @Param("token") String token);

    @Update("""
            UPDATE d_order_paid_event
            SET retry_count = retry_count + 1, next_retry_time = #{nextRetryTime}, last_error = #{error},
                claim_token = NULL, update_time = NOW()
            WHERE order_number = #{orderNumber} AND claim_token = #{token} AND status = 0 AND deleted = 0
            """)
    int markRetry(@Param("orderNumber") String orderNumber, @Param("token") String token,
                  @Param("nextRetryTime") LocalDateTime nextRetryTime, @Param("error") String error);
}
