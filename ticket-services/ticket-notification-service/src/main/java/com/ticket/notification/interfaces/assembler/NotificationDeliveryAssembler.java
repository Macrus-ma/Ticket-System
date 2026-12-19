package com.ticket.notification.interfaces.assembler;

import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.interfaces.dto.NotificationDeliveryResponse;

/**
 * 投递领域模型到管理端响应的转换。
 */
public final class NotificationDeliveryAssembler {

    private NotificationDeliveryAssembler() {
    }

    public static NotificationDeliveryResponse toResponse(NotificationDelivery delivery) {
        return new NotificationDeliveryResponse(
                delivery.id(),
                delivery.eventId(),
                delivery.userId(),
                delivery.channel(),
                delivery.recipient(),
                delivery.title(),
                delivery.content(),
                delivery.status(),
                delivery.attempts(),
                delivery.nextRetryAt(),
                delivery.lastError(),
                delivery.sentAt(),
                delivery.createTime());
    }
}
