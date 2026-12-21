package com.ticket.notification.converter;

import com.ticket.notification.entity.NotificationAudit;
import com.ticket.notification.vo.NotificationAuditResponse;

/**
 * 通知管理审计领域模型到接口响应的转换。
 */
public final class NotificationAuditAssembler {

    private NotificationAuditAssembler() {
    }

    public static NotificationAuditResponse toResponse(NotificationAudit audit) {
        return new NotificationAuditResponse(
                audit.getId(),
                audit.getOperatorId(),
                audit.getAction(),
                audit.getTargetType(),
                audit.getTargetId(),
                audit.getResult(),
                audit.getBeforeState(),
                audit.getAfterState(),
                audit.getDetail(),
                audit.getCreateTime());
    }
}
