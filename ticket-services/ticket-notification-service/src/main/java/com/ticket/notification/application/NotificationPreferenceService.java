package com.ticket.notification.application;

import com.ticket.notification.domain.model.NotificationPreference;
import com.ticket.notification.domain.repository.NotificationPreferenceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 当前用户的站外通知偏好查询与修改。
 */
@Service
@RequiredArgsConstructor
public class NotificationPreferenceService {

    private final NotificationPreferenceRepository preferences;

    @Transactional(readOnly = true)
    public NotificationPreference get(Long userId) {
        return preferences.findByUserId(userId).orElseGet(() -> NotificationPreference.defaults(userId));
    }

    @Transactional(rollbackFor = Exception.class)
    public NotificationPreference update(Long userId, boolean emailEnabled, boolean smsEnabled) {
        LocalDateTime now = LocalDateTime.now();
        NotificationPreference existing = preferences.findByUserId(userId).orElse(null);
        NotificationPreference updated = new NotificationPreference(
                existing == null ? null : existing.id(),
                userId,
                emailEnabled,
                smsEnabled,
                existing == null ? now : existing.createTime(),
                now);
        preferences.upsert(updated);
        return updated;
    }
}
