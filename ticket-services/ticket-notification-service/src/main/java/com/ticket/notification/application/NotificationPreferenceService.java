package com.ticket.notification.application;

import com.ticket.notification.domain.model.NotificationPreference;
import com.ticket.notification.domain.model.NotificationAuditAction;
import com.ticket.notification.domain.model.NotificationAuditTargetType;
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
    private final NotificationAuditService auditService;

    @Transactional(readOnly = true)
    public NotificationPreference get(Long userId) {
        return preferences.findByUserId(userId).orElseGet(() -> NotificationPreference.defaults(userId));
    }

    @Transactional(rollbackFor = Exception.class)
    public NotificationPreference update(Long userId, boolean emailEnabled, boolean smsEnabled) {
        LocalDateTime now = LocalDateTime.now();
        NotificationPreference existing = preferences.findByUserId(userId).orElse(null);
        NotificationPreference before = existing == null
                ? NotificationPreference.defaults(userId) : existing;
        NotificationPreference updated = new NotificationPreference(
                existing == null ? null : existing.id(),
                userId,
                emailEnabled,
                smsEnabled,
                existing == null ? now : existing.createTime(),
                now);
        preferences.upsert(updated);
        auditService.recordSuccess(NotificationAuditAction.PREFERENCE_UPDATE,
                NotificationAuditTargetType.PREFERENCE, String.valueOf(userId), userId,
                preferenceState(before), preferenceState(updated), "保存站外通知偏好");
        return updated;
    }

    private String preferenceState(NotificationPreference preference) {
        return "emailEnabled=" + preference.emailEnabled() + ",smsEnabled=" + preference.smsEnabled();
    }
}
