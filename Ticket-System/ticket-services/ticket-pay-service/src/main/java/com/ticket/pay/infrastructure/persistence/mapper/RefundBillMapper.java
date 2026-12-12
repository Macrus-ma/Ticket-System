package com.ticket.pay.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.pay.infrastructure.persistence.po.RefundBillPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 退款单 Mapper。
 */
@Mapper
public interface RefundBillMapper extends BaseMapper<RefundBillPO> {

    @Select("""
            SELECT order_number FROM d_refund_bill WHERE status = 1 AND deleted = 0 AND next_attempt_at <= #{now}
            ORDER BY next_attempt_at, order_number LIMIT 100
            """)
    List<String> findDue(LocalDateTime now);

    @Update("""
            UPDATE d_refund_bill SET next_attempt_at = #{next}
            WHERE order_number = #{orderNumber} AND status = 1 AND deleted = 0 AND next_attempt_at <= #{now}
            """)
    int claim(@Param("orderNumber") String orderNumber, @Param("now") LocalDateTime now,
              @Param("next") LocalDateTime next);

    @Update("""
            UPDATE d_refund_bill SET order_synchronized = 1
            WHERE order_number = #{orderNumber} AND status = 2 AND deleted = 0
            """)
    void confirmOrderSync(String orderNumber);

    @Update("UPDATE d_refund_bill SET status = 2, refund_time = #{refundTime}, update_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status = 1 AND deleted = 0")
    int successByNumber(@Param("orderNumber") String orderNumber, @Param("refundTime") LocalDateTime refundTime);

    @Update("UPDATE d_refund_bill SET status = 3, reason = #{reason}, update_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status = 1 AND deleted = 0")
    int failByNumber(@Param("orderNumber") String orderNumber, @Param("reason") String reason);
}
