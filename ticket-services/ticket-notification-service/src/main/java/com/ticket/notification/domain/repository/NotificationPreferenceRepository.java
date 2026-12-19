package com.ticket.notification.domain.repository;

import com.ticket.notification.domain.model.NotificationPreference;

import java.util.Optional;

public interface NotificationPreferenceRepository {

    Optional<NotificationPreference> findByUserId(Long userId);

    /**
     * 用户首次修改时插入，之后按 user_id 唯一键更新；并发修改也只能保留一行。
     */
    void upsert(NotificationPreference preference);
}
