package com.ticket.notification.domain.repository;

import com.ticket.common.core.api.PageResult;
import com.ticket.notification.domain.model.NotificationAudit;
import com.ticket.notification.domain.model.NotificationAuditAction;
import com.ticket.notification.domain.model.NotificationAuditResult;

/**
 * 通知管理操作审计仓储。
 */
public interface NotificationAuditRepository {

    void insert(NotificationAudit audit);

    PageResult<NotificationAudit> page(int page, int size, NotificationAuditAction action,
                                       NotificationAuditResult result, Long operatorId);
}
