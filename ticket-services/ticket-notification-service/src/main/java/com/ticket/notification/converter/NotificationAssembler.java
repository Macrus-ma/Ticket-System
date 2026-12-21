package com.ticket.notification.converter;

import com.ticket.notification.entity.Notification;
import com.ticket.notification.vo.NotificationResponse;

/**
 * 通知领域模型到接口响应的转换。只做字段映射，不放业务规则。
 */
public final class NotificationAssembler {

    private NotificationAssembler() {
    }

    public static NotificationResponse toResponse(Notification notification) {
        return new NotificationResponse(
                notification.getId(),
                notification.getType(),
                notification.getTitle(),
                notification.getContent(),
                notification.getOrderNumber(),
                notification.isRead(),
                notification.getOccurredAt(),
                notification.getReadAt(),
                notification.getCreateTime());
    }
}
