package com.ticket.notification.converter;

import com.ticket.notification.entity.NotificationPreference;
import com.ticket.notification.vo.NotificationPreferenceResponse;

/**
 * 用户通知偏好到接口响应的转换。
 */
public final class NotificationPreferenceAssembler {

    private NotificationPreferenceAssembler() {
    }

    public static NotificationPreferenceResponse toResponse(NotificationPreference preference) {
        return new NotificationPreferenceResponse(preference.isEmailEnabled(), preference.isSmsEnabled());
    }
}
