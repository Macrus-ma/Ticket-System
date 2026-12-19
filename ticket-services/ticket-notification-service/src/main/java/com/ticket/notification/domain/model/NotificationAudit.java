package com.ticket.notification.domain.model;

import java.time.LocalDateTime;

/**
 * 通知管理操作审计记录。beforeState/afterState 记录业务状态，detail 记录说明或拒绝原因。
 */
public record NotificationAudit(
        Long id,
        Long operatorId,
        NotificationAuditAction action,
        NotificationAuditTargetType targetType,
        String targetId,
        NotificationAuditResult result,
        String beforeState,
        String afterState,
        String detail,
        LocalDateTime createTime
) {
}
