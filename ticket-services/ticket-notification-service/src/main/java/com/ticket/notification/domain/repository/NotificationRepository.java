package com.ticket.notification.domain.repository;

import com.ticket.common.core.api.PageResult;
import com.ticket.notification.domain.model.Notification;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 站内通知仓储。查询与修改都带 userId，防止跨用户读写。
 */
public interface NotificationRepository {

    void insert(Notification notification);

    boolean existsByEventId(String eventId);

    PageResult<Notification> pageByUser(Long userId, int page, int size);

    long countUnread(Long userId);

    Optional<Notification> findById(Long id);

    int markRead(Long id, Long userId, LocalDateTime readAt);

    int markAllRead(Long userId, LocalDateTime readAt);

    long countReadBefore(LocalDateTime cutoff);

    long deleteReadBefore(LocalDateTime cutoff);
}
