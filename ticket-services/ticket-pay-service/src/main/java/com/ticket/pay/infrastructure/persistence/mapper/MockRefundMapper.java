package com.ticket.pay.infrastructure.persistence.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.util.Optional;

@Mapper
public interface MockRefundMapper {

    @Insert("""
            INSERT INTO d_mock_refund (order_number, refund_number, amount)
            VALUES (#{orderNumber}, #{refundNumber}, #{amount})
            ON DUPLICATE KEY UPDATE amount = amount
            """)
    void record(
            @Param("orderNumber") String orderNumber,
            @Param("refundNumber") String refundNumber,
                @Param("amount") BigDecimal amount);

    @Select("""
            SELECT amount FROM d_mock_refund
            WHERE order_number = #{orderNumber} AND refund_number = #{refundNumber}
            """)
    Optional<BigDecimal> find(
            @Param("orderNumber") String orderNumber,
            @Param("refundNumber") String refundNumber);
}
