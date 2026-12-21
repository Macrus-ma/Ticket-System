package com.ticket.trade.mapper.order;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.trade.entity.order.OrderRequest;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Mapper
public interface OrderRequestMapper extends BaseMapper<OrderRequest> {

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

    /** 用本次租约校验请求版本，过期线程不能覆盖新租约或提交订单。 */
    @Update("""
            UPDATE d_order_request SET state = #{next}, failure_code = #{code}, next_attempt_at = #{nextAt}
            WHERE order_number = #{request.orderNumber} AND state = #{request.state}
              AND next_attempt_at = #{request.nextAttemptAt}
            """)
    int transitionClaimed(@Param("request") OrderRequest request, @Param("next") String next,
                         @Param("code") Integer code, @Param("nextAt") LocalDateTime nextAt);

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
