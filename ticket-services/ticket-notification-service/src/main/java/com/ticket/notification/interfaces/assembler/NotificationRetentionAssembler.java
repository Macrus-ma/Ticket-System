package com.ticket.notification.interfaces.assembler;

import com.ticket.notification.application.NotificationRetentionCleanupResult;
import com.ticket.notification.application.NotificationRetentionPreview;
import com.ticket.notification.interfaces.dto.NotificationRetentionCleanupResponse;
import com.ticket.notification.interfaces.dto.NotificationRetentionPreviewResponse;

/**
 * 通知数据保留清理结果到接口响应的转换。
 */
public final class NotificationRetentionAssembler {

    private NotificationRetentionAssembler() {
    }

    public static NotificationRetentionPreviewResponse toPreviewResponse(NotificationRetentionPreview preview) {
        return new NotificationRetentionPreviewResponse(
                preview.readNotificationDays(),
                preview.deliveryDays(),
                preview.replayedDeadLetterDays(),
                preview.auditDays(),
                preview.readNotifications(),
                preview.sentDeliveries(),
                preview.cancelledDeliveries(),
                preview.replayedDeadLetters(),
                preview.audits());
    }

    public static NotificationRetentionCleanupResponse toCleanupResponse(
            NotificationRetentionCleanupResult result) {
        return new NotificationRetentionCleanupResponse(
                result.deletedReadNotifications(),
                result.deletedSentDeliveries(),
                result.deletedCancelledDeliveries(),
                result.deletedReplayedDeadLetters(),
                result.deletedAudits());
    }
}
