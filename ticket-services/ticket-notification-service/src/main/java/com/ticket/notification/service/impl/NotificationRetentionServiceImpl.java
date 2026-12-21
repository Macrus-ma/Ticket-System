package com.ticket.notification.service.impl;

import com.ticket.notification.dto.NotificationRetentionCleanupResult;
import com.ticket.notification.dto.NotificationRetentionPreview;
import com.ticket.notification.enums.NotificationDeliveryStatus;
import com.ticket.notification.repository.NotificationAuditRepository;
import com.ticket.notification.repository.NotificationDeadLetterRepository;
import com.ticket.notification.repository.NotificationDeliveryRepository;
import com.ticket.notification.repository.NotificationRepository;
import com.ticket.notification.service.NotificationRetentionService;
import com.ticket.notification.support.NotificationRetentionSettings;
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
public class NotificationRetentionServiceImpl implements NotificationRetentionService {

    private final NotificationRepository notificationRepository;
    private final NotificationDeliveryRepository notificationDeliveryRepository;
    private final NotificationDeadLetterRepository notificationDeadLetterRepository;
    private final NotificationAuditRepository notificationAuditRepository;
    private final NotificationRetentionSettings settings;

    @Override
    @Transactional(readOnly = true)
    public NotificationRetentionPreview preview() {
        LocalDateTime now = LocalDateTime.now();
        return new NotificationRetentionPreview(
                settings.readNotificationDays(),
                settings.deliveryDays(),
                settings.replayedDeadLetterDays(),
                settings.auditDays(),
                notificationRepository.countReadBefore(now.minusDays(settings.readNotificationDays())),
                notificationDeliveryRepository.countExpired(NotificationDeliveryStatus.SENT,
                        now.minusDays(settings.deliveryDays())),
                notificationDeliveryRepository.countExpired(NotificationDeliveryStatus.CANCELLED,
                        now.minusDays(settings.deliveryDays())),
                notificationDeadLetterRepository.countReplayedBefore(now.minusDays(settings.replayedDeadLetterDays())),
                notificationAuditRepository.countBefore(now.minusDays(settings.auditDays())));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public NotificationRetentionCleanupResult cleanup() {
        LocalDateTime now = LocalDateTime.now();
        long readNotifications = notificationRepository.deleteReadBefore(
                now.minusDays(settings.readNotificationDays()));
        long sentDeliveries = notificationDeliveryRepository.deleteExpired(NotificationDeliveryStatus.SENT,
                now.minusDays(settings.deliveryDays()));
        long cancelledDeliveries = notificationDeliveryRepository.deleteExpired(NotificationDeliveryStatus.CANCELLED,
                now.minusDays(settings.deliveryDays()));
        long replayedDeadLetters = notificationDeadLetterRepository.deleteReplayedBefore(
                now.minusDays(settings.replayedDeadLetterDays()));
        long auditsDeleted = notificationAuditRepository.deleteBefore(now.minusDays(settings.auditDays()));
        return new NotificationRetentionCleanupResult(
                readNotifications, sentDeliveries, cancelledDeliveries, replayedDeadLetters, auditsDeleted);
    }
}
