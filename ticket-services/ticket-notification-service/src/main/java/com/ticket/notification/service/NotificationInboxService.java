package com.ticket.notification.service;

import com.ticket.common.core.api.PageResult;
import com.ticket.notification.entity.Notification;

public interface NotificationInboxService {

    PageResult<Notification> pageMine(Long userId, int page, int size);

    long unreadCount(Long userId);

    void markRead(Long id, Long userId);

    int markAllRead(Long userId);
}
