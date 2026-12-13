package com.ticket.order.infrastructure.persistence.mapper;

import com.ticket.order.domain.model.OrderStockTask;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface OrderStockTaskMapper {

    @Insert("""
            INSERT INTO d_order_stock_task (order_number, operation, program_id, category_id, quantity, next_attempt_at, traceparent)
            VALUES (#{task.orderNumber}, #{task.operation}, #{task.programId}, #{task.categoryId}, #{task.quantity}, #{now}, #{task.traceparent})
            ON DUPLICATE KEY UPDATE next_attempt_at = next_attempt_at
            """)
    void insert(
            @Param("task") OrderStockTask task,
            @Param("now") LocalDateTime now);

    @Select("""
            SELECT order_number, operation, program_id, category_id, quantity, traceparent
            FROM d_order_stock_task WHERE next_attempt_at <= #{now}
            ORDER BY next_attempt_at, order_number LIMIT #{limit}
            """)
    List<OrderStockTask> findDue(
            @Param("now") LocalDateTime now,
            @Param("limit") int limit);

    @Update("""
            UPDATE d_order_stock_task SET next_attempt_at = #{next}
            WHERE order_number = #{orderNumber} AND operation = #{operation} AND next_attempt_at <= #{now}
            """)
    int claim(
            @Param("orderNumber") String orderNumber,
            @Param("operation") String operation,
              @Param("now") LocalDateTime now,
              @Param("next") LocalDateTime next);

    @Delete("DELETE FROM d_order_stock_task WHERE order_number = #{orderNumber} AND operation = #{operation}")
    void delete(
            @Param("orderNumber") String orderNumber,
            @Param("operation") String operation);
}
