package com.ticket.trade.mapper.ticket;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.trade.entity.ticket.TicketRefund;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface TicketRefundMapper extends BaseMapper<TicketRefund> {

    @Update("""
            UPDATE d_ticket_refund
            SET status = 2, fail_reason = '', completed_at = #{completedAt}, update_time = NOW()
            WHERE id = #{id} AND status = 1
            """)
    int markSuccess(@Param("id") Long id,
                    @Param("completedAt") LocalDateTime completedAt);

    @Update("""
            UPDATE d_ticket_refund
            SET status = 3, fail_reason = #{failReason}, completed_at = #{completedAt}, update_time = NOW()
            WHERE id = #{id} AND status = 1
            """)
    int markFailed(@Param("id") Long id,
                   @Param("failReason") String failReason,
                   @Param("completedAt") LocalDateTime completedAt);

    @Update("""
            UPDATE d_ticket_refund
            SET retry_count = #{retryCount}, next_attempt_at = #{nextAttemptAt},
                fail_reason = #{failReason}, update_time = NOW()
            WHERE id = #{id} AND status = 1
            """)
    int markRetry(@Param("id") Long id,
                  @Param("retryCount") int retryCount,
                  @Param("nextAttemptAt") LocalDateTime nextAttemptAt,
                  @Param("failReason") String failReason);
}
