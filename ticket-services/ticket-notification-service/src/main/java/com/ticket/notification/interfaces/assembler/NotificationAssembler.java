package com.ticket.notification.interfaces.assembler;

import com.ticket.notification.domain.model.Notification;
import com.ticket.notification.interfaces.dto.NotificationResponse;

/**
 * 通知领域模型到接口响应的转换。只做字段映射，不放业务规则。
 */
public final class NotificationAssembler {

    private NotificationAssembler() {
    }

    public static NotificationResponse toResponse(Notification notification) {
        return new NotificationResponse(
                notification.id(),
                notification.type(),
                notification.title(),
                notification.content(),
                notification.orderNumber(),
                notification.isRead(),
                notification.occurredAt(),
                notification.readAt(),
                notification.createTime());
    }
}
