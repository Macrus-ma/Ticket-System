package com.ticket.notification.interfaces.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 当前用户修改站外通知偏好；两个开关都显式提交，避免缺字段被误当成 false。
 */
public record NotificationPreferenceRequest(
        @NotNull Boolean emailEnabled,
        @NotNull Boolean smsEnabled
) {
}
