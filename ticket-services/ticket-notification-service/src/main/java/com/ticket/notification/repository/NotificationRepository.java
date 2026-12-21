package com.ticket.notification.repository;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.common.core.api.PageResult;
import com.ticket.notification.entity.Notification;

import java.time.LocalDateTime;

/**
 * 站内通知仓储。查询与修改都带 userId，防止跨用户读写。
 */
public interface NotificationRepository extends IService<Notification> {

    boolean existsByEventId(String eventId);

    PageResult<Notification> pageByUser(Long userId, int page, int size);

    long countUnread(Long userId);

    int markRead(Long id, Long userId, LocalDateTime readAt);

    int markAllRead(Long userId, LocalDateTime readAt);

    long countReadBefore(LocalDateTime cutoff);

    long deleteReadBefore(LocalDateTime cutoff);
}
