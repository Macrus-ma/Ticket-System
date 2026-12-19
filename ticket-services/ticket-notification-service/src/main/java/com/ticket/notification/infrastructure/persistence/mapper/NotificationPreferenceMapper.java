package com.ticket.notification.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.notification.infrastructure.persistence.po.NotificationPreferencePO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface NotificationPreferenceMapper extends BaseMapper<NotificationPreferencePO> {

    /**
     * 首次保存插入，后续按 user_id 唯一键更新偏好；不能用先查后写，避免并发修改丢失。
     */
    @Insert("""
            INSERT INTO d_notification_preference
                (id, user_id, email_enabled, sms_enabled, create_time, update_time)
            VALUES (#{id}, #{userId}, #{emailEnabled}, #{smsEnabled}, #{createTime}, #{updateTime})
            ON DUPLICATE KEY UPDATE
                email_enabled = VALUES(email_enabled),
                sms_enabled = VALUES(sms_enabled),
                update_time = VALUES(update_time)
            """)
    int upsert(NotificationPreferencePO preference);
}
