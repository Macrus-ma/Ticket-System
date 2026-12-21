package com.ticket.notification.rule;

import com.ticket.notification.channel.DeliveryChannel;
import com.ticket.notification.entity.NotificationPreference;

/** 生成投递记录和实际发送时都需核对当前用户的站外通知偏好。 */
public final class NotificationPreferencePolicy {

    private NotificationPreferencePolicy() {
    }

    public static boolean allows(NotificationPreference preference, DeliveryChannel channel) {
        return switch (channel) {
            case EMAIL -> preference.isEmailEnabled();
            case SMS -> preference.isSmsEnabled();
        };
    }
}
