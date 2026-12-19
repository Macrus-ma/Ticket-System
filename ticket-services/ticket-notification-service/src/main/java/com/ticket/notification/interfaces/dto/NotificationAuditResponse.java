package com.ticket.notification.interfaces.dto;

import com.ticket.notification.domain.model.NotificationAuditAction;
import com.ticket.notification.domain.model.NotificationAuditResult;
import com.ticket.notification.domain.model.NotificationAuditTargetType;

import java.time.LocalDateTime;

/**
 * 通知管理操作审计展示数据。
 */
public record NotificationAuditResponse(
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
