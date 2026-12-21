package com.ticket.notification.vo;

/**
 * 当前用户的站外通知偏好。站内信不在偏好控制范围内。
 */
public record NotificationPreferenceResponse(
        boolean emailEnabled,
        boolean smsEnabled
) {
}
