package com.ticket.trade.mapper.notification;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.trade.entity.notification.NotificationOutboxEvent;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface NotificationOutboxMapper extends BaseMapper<NotificationOutboxEvent> {

    /**
     * 只捞到期待投递的事件；LIMIT 控制一轮巡检量，避免 broker 恢复时一次锁太多行。
     */
    @Select("""
            SELECT id, event_id, event_type, user_id, order_number, message_json, status, attempts,
                   next_retry_at, claim_token, last_error, create_time, sent_at
            FROM d_trade_notification_outbox
            WHERE status = 0 AND next_retry_at <= #{now}
            ORDER BY next_retry_at, id
            LIMIT #{limit}
            """)
    List<NotificationOutboxEvent> findDue(@Param("now") LocalDateTime now,
                                          @Param("limit") int limit);

    /**
     * 多实例抢占：条件更新成功的一方获得 claim_token，并把 next_retry_at 推到租约结束，
     * 进程崩溃后租约到期会自动被下一轮重新捞到。
     */
    @Update("""
            UPDATE d_trade_notification_outbox
            SET claim_token = #{token}, next_retry_at = #{claimUntil}
            WHERE id = #{id} AND status = 0 AND next_retry_at <= #{now}
            """)
    int claim(@Param("id") Long id,
              @Param("token") String token,
              @Param("now") LocalDateTime now,
              @Param("claimUntil") LocalDateTime claimUntil);

    @Update("""
            UPDATE d_trade_notification_outbox
            SET status = 1, attempts = attempts + 1, sent_at = #{sentAt}, claim_token = NULL, last_error = NULL
            WHERE id = #{id} AND status = 0 AND claim_token = #{token}
            """)
    int markSent(@Param("id") Long id,
                 @Param("token") String token,
                 @Param("sentAt") LocalDateTime sentAt);

    @Update("""
            UPDATE d_trade_notification_outbox
            SET attempts = attempts + 1, next_retry_at = #{nextRetryAt}, claim_token = NULL, last_error = #{lastError}
            WHERE id = #{id} AND status = 0 AND claim_token = #{token}
            """)
    int markRetry(@Param("id") Long id,
                  @Param("token") String token,
                  @Param("nextRetryAt") LocalDateTime nextRetryAt,
                  @Param("lastError") String lastError);
}
