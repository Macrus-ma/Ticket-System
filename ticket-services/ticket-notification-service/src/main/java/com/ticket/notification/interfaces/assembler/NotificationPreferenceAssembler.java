package com.ticket.notification.interfaces.assembler;

import com.ticket.notification.domain.model.NotificationPreference;
import com.ticket.notification.interfaces.dto.NotificationPreferenceResponse;

/**
 * 用户通知偏好到接口响应的转换。
 */
public final class NotificationPreferenceAssembler {

    private NotificationPreferenceAssembler() {
    }

    public static NotificationPreferenceResponse toResponse(NotificationPreference preference) {
        return new NotificationPreferenceResponse(preference.emailEnabled(), preference.smsEnabled());
    }
}
