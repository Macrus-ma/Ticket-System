package com.ticket.notification.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.notification.entity.NotificationDelivery;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface NotificationDeliveryMapper extends BaseMapper<NotificationDelivery> {

    /**
     * 捞取到期的站外投递任务；只扫待投递状态，LIMIT 控制单轮发送量。
     */
    @Select("""
            SELECT id, notification_id, event_id, user_id, channel, recipient, title, content, status,
                   attempts, next_retry_at, claim_token, last_error, sent_at, create_time
            FROM d_notification_delivery
            WHERE status = 0 AND next_retry_at <= #{now}
            ORDER BY next_retry_at, id
            LIMIT #{limit}
            """)
    List<NotificationDelivery> findDue(@Param("now") LocalDateTime now,
                                       @Param("limit") int limit);

    /**
     * 多实例抢占：与发件箱相同的租约机制，进程崩溃后到期自动被下一轮捞起。
     */
    @Update("""
            UPDATE d_notification_delivery
            SET claim_token = #{token}, next_retry_at = #{claimUntil}
            WHERE id = #{id} AND status = 0 AND next_retry_at <= #{now}
            """)
    int claim(@Param("id") Long id,
              @Param("token") String token,
              @Param("now") LocalDateTime now,
              @Param("claimUntil") LocalDateTime claimUntil);

    @Update("""
            UPDATE d_notification_delivery
            SET recipient = #{recipient}
            WHERE id = #{id} AND status = 0 AND claim_token = #{token}
            """)
    int updateRecipient(@Param("id") Long id,
                        @Param("token") String token,
                        @Param("recipient") String recipient);

    @Update("""
            UPDATE d_notification_delivery
            SET status = 1, attempts = #{attempts}, sent_at = #{sentAt}, claim_token = NULL, last_error = NULL
            WHERE id = #{id} AND status = 0 AND claim_token = #{token}
            """)
    int markSent(@Param("id") Long id,
                 @Param("token") String token,
                 @Param("attempts") int attempts,
                 @Param("sentAt") LocalDateTime sentAt);

    @Update("""
            UPDATE d_notification_delivery
            SET attempts = #{attempts}, next_retry_at = #{nextRetryAt}, claim_token = NULL, last_error = #{lastError}
            WHERE id = #{id} AND status = 0 AND claim_token = #{token}
            """)
    int markRetry(@Param("id") Long id,
                  @Param("token") String token,
                  @Param("attempts") int attempts,
                  @Param("nextRetryAt") LocalDateTime nextRetryAt,
                  @Param("lastError") String lastError);

    @Update("""
            UPDATE d_notification_delivery
            SET status = 2, attempts = #{attempts}, claim_token = NULL, last_error = #{lastError}
            WHERE id = #{id} AND status = 0 AND claim_token = #{token}
            """)
    int markFailed(@Param("id") Long id,
                   @Param("token") String token,
                   @Param("attempts") int attempts,
                   @Param("lastError") String lastError);

    @Update("""
            UPDATE d_notification_delivery
            SET status = 3, claim_token = NULL, last_error = #{reason}
            WHERE id = #{id} AND status = 0 AND claim_token = #{token}
            """)
    int markCancelled(@Param("id") Long id,
                      @Param("token") String token,
                      @Param("reason") String reason);

    /**
     * 人工重试只对最终失败记录生效：重置尝试次数并让它在下一次调度立即可投递，
     * 不直接在这里发送，避免管理端请求线程承担渠道超时和失败处理。
     */
    @Update("""
            UPDATE d_notification_delivery
            SET status = 0, attempts = 0, next_retry_at = #{now}, claim_token = NULL,
                last_error = NULL, sent_at = NULL
            WHERE id = #{id} AND status = 2
            """)
    int retryFailed(@Param("id") Long id,
                    @Param("now") LocalDateTime now);

    @Select("SELECT COUNT(*) FROM d_notification_delivery WHERE status = 1 AND sent_at < #{cutoff}")
    long countSentBefore(@Param("cutoff") LocalDateTime cutoff);

    @Select("SELECT COUNT(*) FROM d_notification_delivery WHERE status = 3 AND update_time < #{cutoff}")
    long countCancelledBefore(@Param("cutoff") LocalDateTime cutoff);

    @Delete("DELETE FROM d_notification_delivery WHERE status = 1 AND sent_at < #{cutoff}")
    long deleteSentBefore(@Param("cutoff") LocalDateTime cutoff);

    @Delete("DELETE FROM d_notification_delivery WHERE status = 3 AND update_time < #{cutoff}")
    long deleteCancelledBefore(@Param("cutoff") LocalDateTime cutoff);
}
