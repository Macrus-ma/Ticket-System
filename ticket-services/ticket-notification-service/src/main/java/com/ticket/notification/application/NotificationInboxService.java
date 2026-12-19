package com.ticket.notification.application;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.notification.domain.model.Notification;
import com.ticket.notification.domain.repository.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 站内信查询与已读用例。所有查询都按登录用户隔离，不能凭通知 ID 越权读取别人的通知。
 */
@Service
@RequiredArgsConstructor
public class NotificationInboxService {

    private static final int MAX_PAGE_SIZE = 100;

    private final NotificationRepository notifications;
    private final ApplicationEventPublisher events;

    @Transactional(readOnly = true)
    public PageResult<Notification> pageMine(Long userId, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        return notifications.pageByUser(userId, safePage, safeSize);
    }

    @Transactional(readOnly = true)
    public long unreadCount(Long userId) {
        return notifications.countUnread(userId);
    }

    @Transactional
    public void markRead(Long id, Long userId) {
        Notification notification = notifications.findById(id).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "通知不存在"));
        if (!notification.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权操作他人的通知");
        }
        if (notification.isRead()) {
            return;
        }
        if (notifications.markRead(id, userId, LocalDateTime.now()) > 0) {
            events.publishEvent(new NotificationUnreadChangedEvent(userId));
        }
    }

    @Transactional
    public int markAllRead(Long userId) {
        int updated = notifications.markAllRead(userId, LocalDateTime.now());
        if (updated > 0) {
            events.publishEvent(new NotificationUnreadChangedEvent(userId));
        }
        return updated;
    }
}
