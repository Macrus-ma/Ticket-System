package com.ticket.notification.service;

import com.ticket.notification.entity.NotificationPreference;

public interface NotificationPreferenceService {

    NotificationPreference get(Long userId);

    NotificationPreference update(Long userId, boolean emailEnabled, boolean smsEnabled);
}
