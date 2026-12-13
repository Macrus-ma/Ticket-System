package com.ticket.pay.infrastructure.persistence.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface PayOrderNotificationMapper {

    @Insert("""
            INSERT INTO d_pay_order_notification (order_number, operation, next_attempt_at, traceparent)
            VALUES (#{orderNumber}, #{operation}, #{now}, #{traceparent})
            ON DUPLICATE KEY UPDATE next_attempt_at = next_attempt_at
            """)
    void enqueue(
            @Param("orderNumber") String orderNumber,
            @Param("operation") String operation,
                 @Param("now") LocalDateTime now,
                 @Param("traceparent") String traceparent);

    @Select("""
            SELECT order_number, operation, traceparent FROM d_pay_order_notification
            WHERE next_attempt_at <= #{now} ORDER BY next_attempt_at, order_number LIMIT 100
            """)
    List<Notification> findDue(LocalDateTime now);

    @Update("""
            UPDATE d_pay_order_notification SET next_attempt_at = #{next}
            WHERE order_number = #{orderNumber} AND operation = #{operation} AND next_attempt_at <= #{now}
            """)
    int claim(
            @Param("orderNumber") String orderNumber,
            @Param("operation") String operation,
              @Param("now") LocalDateTime now,
              @Param("next") LocalDateTime next);

    @Delete("DELETE FROM d_pay_order_notification WHERE order_number = #{orderNumber} AND operation = #{operation}")
    void acknowledge(
            @Param("orderNumber") String orderNumber,
            @Param("operation") String operation);

    record Notification(String orderNumber, String operation, String traceparent) {
    }
}
