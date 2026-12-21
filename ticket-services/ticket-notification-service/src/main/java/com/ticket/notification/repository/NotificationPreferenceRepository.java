package com.ticket.notification.repository;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.notification.entity.NotificationPreference;

import java.util.Optional;

public interface NotificationPreferenceRepository extends IService<NotificationPreference> {

    Optional<NotificationPreference> findByUserId(Long userId);

    /**
     * 用户首次修改时插入，之后按 user_id 唯一键更新；并发修改也只能保留一行。
     */
    void upsert(NotificationPreference preference);
}
