package com.ticket.notification.domain.model;

import com.ticket.notification.domain.channel.DeliveryChannel;

import java.time.LocalDateTime;

/**
 * 用户的站外通知偏好。站内信始终接收，偏好只控制邮件与短信；
 * 没有记录时视为两项都开启。
 */
public record NotificationPreference(
        Long id,
        Long userId,
        boolean emailEnabled,
        boolean smsEnabled,
        LocalDateTime createTime,
        LocalDateTime updateTime
) {

    public static NotificationPreference defaults(Long userId) {
        return new NotificationPreference(null, userId, true, true, null, null);
    }

    public boolean allows(DeliveryChannel channel) {
        return switch (channel) {
            case EMAIL -> emailEnabled;
            case SMS -> smsEnabled;
        };
    }
}
