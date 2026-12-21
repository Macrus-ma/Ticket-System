package com.ticket.notification.service.impl;

import com.ticket.notification.entity.NotificationPreference;
import com.ticket.notification.enums.NotificationAuditAction;
import com.ticket.notification.enums.NotificationAuditTargetType;
import com.ticket.notification.repository.NotificationPreferenceRepository;
import com.ticket.notification.service.NotificationAuditService;
import com.ticket.notification.service.NotificationPreferenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 当前用户的站外通知偏好查询与修改。
 */
@Service
@RequiredArgsConstructor
public class NotificationPreferenceServiceImpl implements NotificationPreferenceService {

    private final NotificationPreferenceRepository notificationPreferenceRepository;
    private final NotificationAuditService auditService;

    @Override
    @Transactional(readOnly = true)
    public NotificationPreference get(Long userId) {
        return notificationPreferenceRepository.findByUserId(userId).
                orElseGet(() -> NotificationPreference.builder().userId(userId).build());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public NotificationPreference update(Long userId, boolean emailEnabled, boolean smsEnabled) {
        LocalDateTime now = LocalDateTime.now();
        NotificationPreference existing = notificationPreferenceRepository.findByUserId(userId).orElse(null);
        NotificationPreference before = existing == null
                ? NotificationPreference.builder().userId(userId).build() : existing;
        NotificationPreference updated = NotificationPreference.builder().
                id(existing == null ? null : existing.getId()).
                userId(userId).
                emailEnabled(emailEnabled).
                smsEnabled(smsEnabled).
                createTime(existing == null ? now : existing.getCreateTime()).
                updateTime(now).
                build();
        notificationPreferenceRepository.upsert(updated);
        auditService.recordSuccess(NotificationAuditAction.PREFERENCE_UPDATE,
                NotificationAuditTargetType.PREFERENCE, String.valueOf(userId), userId,
                preferenceState(before), preferenceState(updated), "保存站外通知偏好");
        return updated;
    }

    private String preferenceState(NotificationPreference preference) {
        return "emailEnabled=" + preference.isEmailEnabled() + ",smsEnabled=" + preference.isSmsEnabled();
    }
}
