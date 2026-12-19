package com.ticket.notification.interfaces.assembler;

import com.ticket.notification.domain.model.NotificationAudit;
import com.ticket.notification.interfaces.dto.NotificationAuditResponse;

/**
 * 通知管理审计领域模型到接口响应的转换。
 */
public final class NotificationAuditAssembler {

    private NotificationAuditAssembler() {
    }

    public static NotificationAuditResponse toResponse(NotificationAudit audit) {
        return new NotificationAuditResponse(
                audit.id(),
                audit.operatorId(),
                audit.action(),
                audit.targetType(),
                audit.targetId(),
                audit.result(),
                audit.beforeState(),
                audit.afterState(),
                audit.detail(),
                audit.createTime());
    }
}
