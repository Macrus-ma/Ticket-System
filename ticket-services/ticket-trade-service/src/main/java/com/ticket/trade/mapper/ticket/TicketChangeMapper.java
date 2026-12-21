package com.ticket.trade.mapper.ticket;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.trade.entity.ticket.TicketChange;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface TicketChangeMapper extends BaseMapper<TicketChange> {

    @Update("""
            UPDATE d_ticket_change
            SET status = 2, fail_reason = '', completed_at = #{completedAt},
                next_attempt_at = #{completedAt}, update_time = NOW()
            WHERE id = #{id} AND status = 1
            """)
    int markSuccess(@Param("id") Long id,
                    @Param("completedAt") LocalDateTime completedAt);

    @Update("""
            UPDATE d_ticket_change
            SET status = 3, fail_reason = #{failReason}, completed_at = #{completedAt},
                next_attempt_at = #{completedAt}, update_time = NOW()
            WHERE id = #{id} AND status = 1
            """)
    int markFailed(@Param("id") Long id,
                   @Param("failReason") String failReason,
                   @Param("completedAt") LocalDateTime completedAt);

    @Update("""
            UPDATE d_ticket_change
            SET retry_count = #{retryCount}, next_attempt_at = #{nextAttemptAt},
                fail_reason = #{failReason}, update_time = NOW()
            WHERE id = #{id} AND status = 1
            """)
    int markRetry(@Param("id") Long id,
                  @Param("retryCount") int retryCount,
                  @Param("nextAttemptAt") LocalDateTime nextAttemptAt,
                  @Param("failReason") String failReason);

    @Update("""
            UPDATE d_ticket_change
            SET to_seat_info = #{toSeatInfo}, update_time = NOW()
            WHERE id = #{id}
            """)
    int updateToSeatInfo(@Param("id") Long id,
                         @Param("toSeatInfo") String toSeatInfo);

    @Update("""
            UPDATE d_ticket_change
            SET status = 4, pay_channel = #{payChannel}, pay_bill_no = #{payBillNo},
                pay_expire_at = #{payExpireAt}, next_attempt_at = #{nextAttemptAt},
                fail_reason = '', update_time = NOW()
            WHERE id = #{id} AND status = 1
            """)
    int markPendingPay(@Param("id") Long id,
                       @Param("payChannel") String payChannel,
                       @Param("payBillNo") String payBillNo,
                       @Param("payExpireAt") LocalDateTime payExpireAt,
                       @Param("nextAttemptAt") LocalDateTime nextAttemptAt);

    @Update("""
            UPDATE d_ticket_change
            SET status = 1, paid_time = #{paidTime}, next_attempt_at = #{nextAttemptAt},
                fail_reason = '', update_time = NOW()
            WHERE id = #{id} AND status = 4
            """)
    int markPaid(@Param("id") Long id,
                 @Param("paidTime") LocalDateTime paidTime,
                 @Param("nextAttemptAt") LocalDateTime nextAttemptAt);

    @Update("""
            UPDATE d_ticket_change
            SET retry_count = #{retryCount}, next_attempt_at = #{nextAttemptAt},
                fail_reason = #{failReason}, update_time = NOW()
            WHERE id = #{id} AND status = 4
            """)
    int markPendingRetry(@Param("id") Long id,
                         @Param("retryCount") int retryCount,
                         @Param("nextAttemptAt") LocalDateTime nextAttemptAt,
                         @Param("failReason") String failReason);

    @Update("""
            UPDATE d_ticket_change
            SET status = 3, fail_reason = #{failReason}, completed_at = #{completedAt},
                next_attempt_at = #{completedAt}, update_time = NOW()
            WHERE id = #{id} AND status = 4
            """)
    int markFailedFromPending(@Param("id") Long id,
                              @Param("failReason") String failReason,
                              @Param("completedAt") LocalDateTime completedAt);

    @Update("""
            UPDATE d_ticket_change
            SET refund_request_no = #{refundRequestNo}, refund_purpose = #{refundPurpose},
                refund_status = 1, next_attempt_at = #{nextAttemptAt},
                refund_fail_reason = '', update_time = NOW()
            WHERE id = #{id} AND refund_status = 0
            """)
    int markRefundInitiated(@Param("id") Long id,
                            @Param("refundRequestNo") String refundRequestNo,
                            @Param("refundPurpose") String refundPurpose,
                            @Param("nextAttemptAt") LocalDateTime nextAttemptAt);

    @Update("""
            UPDATE d_ticket_change
            SET refund_status = 2, refund_fail_reason = '', fail_reason = '', update_time = NOW()
            WHERE id = #{id} AND refund_status IN (1, 2)
            """)
    int markRefundSuccess(@Param("id") Long id);

    @Update("""
            UPDATE d_ticket_change
            SET refund_status = 3, refund_fail_reason = #{failReason}, update_time = NOW()
            WHERE id = #{id} AND refund_status = 1
            """)
    int markRefundFailed(@Param("id") Long id,
                         @Param("failReason") String failReason);

    @Update("""
            UPDATE d_ticket_change
            SET retry_count = #{retryCount}, next_attempt_at = #{nextAttemptAt},
                fail_reason = #{failReason}, update_time = NOW()
            WHERE id = #{id} AND refund_status = 1
            """)
    int markRefundRetry(@Param("id") Long id,
                        @Param("retryCount") int retryCount,
                        @Param("nextAttemptAt") LocalDateTime nextAttemptAt,
                        @Param("failReason") String failReason);

    @Update("""
            UPDATE d_ticket_change
            SET retry_count = #{retryCount}, next_attempt_at = #{nextAttemptAt}, update_time = NOW()
            WHERE id = #{id} AND status = 3 AND refund_status = 0
            """)
    int scheduleLateCheck(@Param("id") Long id,
                          @Param("retryCount") int retryCount,
                          @Param("nextAttemptAt") LocalDateTime nextAttemptAt);
}
