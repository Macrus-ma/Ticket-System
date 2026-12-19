package com.ticket.notification.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.notification.infrastructure.persistence.po.NotificationDeadLetterPO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface NotificationDeadLetterMapper extends BaseMapper<NotificationDeadLetterPO> {

    /**
     * 死信按 eventId 幂等落库：同一事件再次失败时只刷新错误与尝试次数并回到待处理，
     * 避免管理端看到大量重复死信；解析失败无 eventId（列可空）时每次新增。
     * 跨实例并发失败也要保证只有一条记录，因此使用数据库 upsert 而不是先查后写。
     */
    @Insert("""
            INSERT INTO d_notification_dead_letter
                (id, event_id, event_type, order_number, user_id, message_json, error_message,
                 attempts, status, replay_count, last_replayed_at, create_time)
            VALUES (#{id}, #{eventId}, #{eventType}, #{orderNumber}, #{userId}, #{messageJson}, #{errorMessage},
                    #{attempts}, #{status}, #{replayCount}, #{lastReplayedAt}, #{createTime})
            ON DUPLICATE KEY UPDATE
                event_type = VALUES(event_type),
                order_number = VALUES(order_number),
                user_id = VALUES(user_id),
                message_json = VALUES(message_json),
                error_message = VALUES(error_message),
                attempts = VALUES(attempts),
                status = 0
            """)
    int upsert(NotificationDeadLetterPO deadLetter);

    /**
     * attempts 作为乐观条件：发布期间消费端若再次失败会提升 attempts 并把状态重置为待处理，
     * 此时本更新必须失败，不能把新失败误标成已重放。
     */
    @Update("""
            UPDATE d_notification_dead_letter
            SET status = 1, replay_count = replay_count + 1, last_replayed_at = #{replayedAt}
            WHERE id = #{id} AND status = 0 AND attempts = #{expectedAttempts}
            """)
    int markReplayed(@Param("id") Long id, @Param("expectedAttempts") int expectedAttempts,
                     @Param("replayedAt") LocalDateTime replayedAt);
}
