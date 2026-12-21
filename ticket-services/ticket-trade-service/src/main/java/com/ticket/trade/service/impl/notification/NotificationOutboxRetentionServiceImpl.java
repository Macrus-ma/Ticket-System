package com.ticket.trade.service.impl.notification;

import com.ticket.trade.dto.notification.NotificationOutboxRetentionCleanupResult;
import com.ticket.trade.dto.notification.NotificationOutboxRetentionPreview;
import com.ticket.trade.repository.notification.NotificationOutboxRepository;
import com.ticket.trade.service.notification.NotificationOutboxRetentionService;
import com.ticket.trade.support.notification.NotificationOutboxRetentionSettings;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 通知 Outbox 已中继事件清理；待中继事件无论多老都不会被删除。
 */
@Service
@RequiredArgsConstructor
public class NotificationOutboxRetentionServiceImpl implements NotificationOutboxRetentionService {

    private final NotificationOutboxRepository notificationOutboxRepository;
    private final NotificationOutboxRetentionSettings settings;

    @Override
    @Transactional(readOnly = true)
    public NotificationOutboxRetentionPreview preview() {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(settings.sentDays());
        return new NotificationOutboxRetentionPreview(settings.sentDays(), notificationOutboxRepository.countSentBefore(cutoff));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public NotificationOutboxRetentionCleanupResult cleanup() {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(settings.sentDays());
        return new NotificationOutboxRetentionCleanupResult(notificationOutboxRepository.deleteSentBefore(cutoff));
    }
}
