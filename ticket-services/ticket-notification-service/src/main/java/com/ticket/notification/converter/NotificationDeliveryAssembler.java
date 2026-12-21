package com.ticket.notification.converter;

import com.ticket.notification.entity.NotificationDelivery;
import com.ticket.notification.vo.NotificationDeliveryResponse;

/**
 * 投递领域模型到管理端响应的转换。
 */
public final class NotificationDeliveryAssembler {

    private NotificationDeliveryAssembler() {
    }

    public static NotificationDeliveryResponse toResponse(NotificationDelivery delivery) {
        return new NotificationDeliveryResponse(
                delivery.getId(),
                delivery.getEventId(),
                delivery.getUserId(),
                delivery.getChannel(),
                delivery.getRecipient(),
                delivery.getTitle(),
                delivery.getContent(),
                delivery.getStatus(),
                delivery.getAttempts(),
                delivery.getNextRetryAt(),
                delivery.getLastError(),
                delivery.getSentAt(),
                delivery.getCreateTime());
    }
}
