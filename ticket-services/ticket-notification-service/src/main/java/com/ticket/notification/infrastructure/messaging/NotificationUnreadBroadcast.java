package com.ticket.notification.infrastructure.messaging;

/**
 * Redis Pub/Sub 中的未读数广播载荷。
 */
public record NotificationUnreadBroadcast(
        String instanceId,
        Long userId,
        long unreadCount
) {
}
