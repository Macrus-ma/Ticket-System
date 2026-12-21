package com.ticket.notification.service;

import com.ticket.common.core.api.PageResult;
import com.ticket.notification.entity.NotificationAudit;
import com.ticket.notification.enums.NotificationAuditAction;
import com.ticket.notification.enums.NotificationAuditResult;
import com.ticket.notification.enums.NotificationAuditTargetType;

public interface NotificationAuditService {

    void recordSuccess(NotificationAuditAction action, NotificationAuditTargetType targetType,
                              String targetId, Long operatorId, String beforeState, String afterState,
                              String detail);

    void recordFailure(NotificationAuditAction action, NotificationAuditTargetType targetType,
                              String targetId, Long operatorId, String beforeState, String afterState,
                              NotificationAuditResult result, String detail);

    PageResult<NotificationAudit> page(int page, int size, NotificationAuditAction action,
                                              NotificationAuditResult result, Long operatorId);
}
