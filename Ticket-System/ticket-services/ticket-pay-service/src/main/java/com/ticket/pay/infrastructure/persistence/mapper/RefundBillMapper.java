package com.ticket.pay.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.pay.infrastructure.persistence.po.RefundBillPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 退款单 Mapper。
 */
@Mapper
public interface RefundBillMapper extends BaseMapper<RefundBillPO> {

    @Update("UPDATE d_refund_bill SET status = 2, refund_time = #{refundTime}, update_time = NOW() "
            + "WHERE id = #{id} AND status = 1 AND deleted = 0")
    int successById(@Param("id") Long id, @Param("refundTime") LocalDateTime refundTime);

    @Update("UPDATE d_refund_bill SET status = 3, reason = #{reason}, update_time = NOW() "
            + "WHERE id = #{id} AND status = 1 AND deleted = 0")
    int failById(@Param("id") Long id, @Param("reason") String reason);
}
