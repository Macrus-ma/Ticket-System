package com.ticket.order.infrastructure.persistence.mapper;

import com.ticket.order.domain.model.OrderRequest;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Mapper
public interface OrderRequestMapper {

    @Insert("""
            INSERT INTO d_order_request
                (order_number, user_id, client_token, fingerprint, command_json, state, next_attempt_at, deadline_at)
            VALUES (#{orderNumber}, #{userId}, #{clientToken}, #{fingerprint}, #{commandJson},
                    #{state}, #{nextAttemptAt}, #{deadlineAt})
            """)
    void insert(OrderRequest request);

    @Select("SELECT * FROM d_order_request WHERE user_id = #{userId} AND client_token = #{token}")
    Optional<OrderRequest> findByToken(
            @Param("userId") Long userId,
            @Param("token") String token);

    @Select("SELECT * FROM d_order_request WHERE order_number = #{orderNumber}")
    Optional<OrderRequest> findByNumber(String orderNumber);

    @Select("""
            SELECT * FROM d_order_request
            WHERE state = #{state} AND next_attempt_at <= #{now}
            ORDER BY next_attempt_at, order_number LIMIT #{limit}
            """)
    List<OrderRequest> findDue(
            @Param("state") String state,
            @Param("now") LocalDateTime now,
                               @Param("limit") int limit);

    @Update("""
            UPDATE d_order_request SET next_attempt_at = #{next}
            WHERE order_number = #{orderNumber} AND state = #{state} AND next_attempt_at <= #{now}
            """)
    int claim(
            @Param("orderNumber") String orderNumber,
            @Param("state") String state,
              @Param("now") LocalDateTime now,
              @Param("next") LocalDateTime next);

    @Update("""
            UPDATE d_order_request SET state = #{next}, failure_code = #{failureCode},
                next_attempt_at = #{now}
            WHERE order_number = #{orderNumber} AND state = #{previous}
            """)
    int transition(
            @Param("orderNumber") String orderNumber,
            @Param("previous") String previous,
                   @Param("next") String next,
                   @Param("failureCode") Integer failureCode,
                   @Param("now") LocalDateTime now);
}
