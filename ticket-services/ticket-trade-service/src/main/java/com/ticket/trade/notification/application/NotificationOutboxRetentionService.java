package com.ticket.trade.notification.application;

import com.ticket.trade.notification.application.support.NotificationOutboxRetentionSettings;
import com.ticket.trade.notification.domain.repository.NotificationOutboxRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 通知 Outbox 已中继事件清理；待中继事件无论多老都不会被删除。
 */
@Service
@RequiredArgsConstructor
public class NotificationOutboxRetentionService {

    private final NotificationOutboxRepository outbox;
    private final NotificationOutboxRetentionSettings settings;

    @Transactional(readOnly = true)
    public NotificationOutboxRetentionPreview preview() {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(settings.sentDays());
        return new NotificationOutboxRetentionPreview(settings.sentDays(), outbox.countSentBefore(cutoff));
    }

    @Transactional(rollbackFor = Exception.class)
    public NotificationOutboxRetentionCleanupResult cleanup() {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(settings.sentDays());
        return new NotificationOutboxRetentionCleanupResult(outbox.deleteSentBefore(cutoff));
    }
}
