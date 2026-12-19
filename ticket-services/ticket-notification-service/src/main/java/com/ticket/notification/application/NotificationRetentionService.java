package com.ticket.notification.application;

import com.ticket.notification.application.support.NotificationRetentionSettings;
import com.ticket.notification.domain.model.NotificationDeliveryStatus;
import com.ticket.notification.domain.repository.NotificationAuditRepository;
import com.ticket.notification.domain.repository.NotificationDeadLetterRepository;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import com.ticket.notification.domain.repository.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 通知数据保留清理。清理范围只包含已读站内信、已结束投递、已重放死信、已中继 Outbox
 * 及到期审计；待处理、未读、最终失败和已取消未过期的数据不会被删除。
 */
@Service
@RequiredArgsConstructor
public class NotificationRetentionService {

    private final NotificationRepository notifications;
    private final NotificationDeliveryRepository deliveries;
    private final NotificationDeadLetterRepository deadLetters;
    private final NotificationAuditRepository audits;
    private final NotificationRetentionSettings settings;

    @Transactional(readOnly = true)
    public NotificationRetentionPreview preview() {
        LocalDateTime now = LocalDateTime.now();
        return new NotificationRetentionPreview(
                settings.readNotificationDays(),
                settings.deliveryDays(),
                settings.replayedDeadLetterDays(),
                settings.auditDays(),
                notifications.countReadBefore(now.minusDays(settings.readNotificationDays())),
                deliveries.countExpired(NotificationDeliveryStatus.SENT,
                        now.minusDays(settings.deliveryDays())),
                deliveries.countExpired(NotificationDeliveryStatus.CANCELLED,
                        now.minusDays(settings.deliveryDays())),
                deadLetters.countReplayedBefore(now.minusDays(settings.replayedDeadLetterDays())),
                audits.countBefore(now.minusDays(settings.auditDays())));
    }

    @Transactional(rollbackFor = Exception.class)
    public NotificationRetentionCleanupResult cleanup() {
        LocalDateTime now = LocalDateTime.now();
        long readNotifications = notifications.deleteReadBefore(
                now.minusDays(settings.readNotificationDays()));
        long sentDeliveries = deliveries.deleteExpired(NotificationDeliveryStatus.SENT,
                now.minusDays(settings.deliveryDays()));
        long cancelledDeliveries = deliveries.deleteExpired(NotificationDeliveryStatus.CANCELLED,
                now.minusDays(settings.deliveryDays()));
        long replayedDeadLetters = deadLetters.deleteReplayedBefore(
                now.minusDays(settings.replayedDeadLetterDays()));
        long auditsDeleted = audits.deleteBefore(now.minusDays(settings.auditDays()));
        return new NotificationRetentionCleanupResult(
                readNotifications, sentDeliveries, cancelledDeliveries, replayedDeadLetters, auditsDeleted);
    }
}
