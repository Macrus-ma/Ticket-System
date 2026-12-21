package com.ticket.notification.service.impl;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.notification.dto.NotificationUnreadChangedEvent;
import com.ticket.notification.entity.Notification;
import com.ticket.notification.repository.NotificationRepository;
import com.ticket.notification.service.NotificationInboxService;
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
public class NotificationInboxServiceImpl implements NotificationInboxService {

    private static final int MAX_PAGE_SIZE = 100;

    private final NotificationRepository notificationRepository;
    private final ApplicationEventPublisher events;

    @Override
    @Transactional(readOnly = true)
    public PageResult<Notification> pageMine(Long userId, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        return notificationRepository.pageByUser(userId, safePage, safeSize);
    }

    @Override
    @Transactional(readOnly = true)
    public long unreadCount(Long userId) {
        return notificationRepository.countUnread(userId);
    }

    @Override
    @Transactional
    public void markRead(Long id, Long userId) {
        Notification notification = notificationRepository.getOptById(id).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "通知不存在"));
        if (!notification.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权操作他人的通知");
        }
        if (notification.isRead()) {
            return;
        }
        if (notificationRepository.markRead(id, userId, LocalDateTime.now()) > 0) {
            events.publishEvent(new NotificationUnreadChangedEvent(userId));
        }
    }

    @Override
    @Transactional
    public int markAllRead(Long userId) {
        int updated = notificationRepository.markAllRead(userId, LocalDateTime.now());
        if (updated > 0) {
            events.publishEvent(new NotificationUnreadChangedEvent(userId));
        }
        return updated;
    }
}
