package com.ticket.notification.service.impl;

import com.ticket.notification.dto.NotificationUnreadChangedEvent;
import com.ticket.notification.port.NotificationUnreadPublisher;
import com.ticket.notification.repository.NotificationRepository;
import com.ticket.notification.support.NotificationSseRegistry;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 事务提交后广播未读数：先推本实例连接，再发布到 Redis 通知其他实例。
 * 广播失败只记日志，不能影响已经提交的通知写入或已读操作。
 */
@Component
@RequiredArgsConstructor
public class NotificationUnreadBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(NotificationUnreadBroadcaster.class);

    private final NotificationRepository notificationRepository;
    private final NotificationSseRegistry sseRegistry;
    private final NotificationUnreadPublisher unreadPublisher;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onUnreadChanged(NotificationUnreadChangedEvent event) {
        try {
            long unreadCount = notificationRepository.countUnread(event.userId());
            sseRegistry.sendToUser(event.userId(), unreadCount);
            unreadPublisher.publish(event.userId(), unreadCount);
        } catch (RuntimeException e) {
            log.warn("通知未读数广播失败，已跳过本次实时更新 userId={}", event.userId(), e);
        }
    }
}
