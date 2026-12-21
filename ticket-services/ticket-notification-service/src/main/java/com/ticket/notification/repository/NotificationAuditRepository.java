package com.ticket.notification.repository;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.common.core.api.PageResult;
import com.ticket.notification.entity.NotificationAudit;
import com.ticket.notification.enums.NotificationAuditAction;
import com.ticket.notification.enums.NotificationAuditResult;

import java.time.LocalDateTime;

/**
 * 通知管理操作审计仓储。
 */
public interface NotificationAuditRepository extends IService<NotificationAudit> {

    PageResult<NotificationAudit> page(int page, int size, NotificationAuditAction action,
                                       NotificationAuditResult result, Long operatorId);

    long countBefore(LocalDateTime cutoff);

    long deleteBefore(LocalDateTime cutoff);
}
