package com.ticket.notification.service.impl;

import com.ticket.common.core.api.PageResult;
import com.ticket.notification.entity.NotificationAudit;
import com.ticket.notification.enums.NotificationAuditAction;
import com.ticket.notification.enums.NotificationAuditResult;
import com.ticket.notification.repository.NotificationAuditRepository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 审计服务单测共用的内存仓储，只保留写入顺序与分页参数。
 */
final class InMemoryNotificationAuditRepository extends NotificationTestRepositorySupport<NotificationAudit>
        implements NotificationAuditRepository {

    final List<NotificationAudit> audits = new ArrayList<>();

    int page;

    int size;

    @Override
    public boolean save(NotificationAudit audit) {
        audits.add(audit);
        return true;
    }

    @Override
    public PageResult<NotificationAudit> page(int page, int size, NotificationAuditAction action,
                                              NotificationAuditResult result, Long operatorId) {
        this.page = page;
        this.size = size;
        return PageResult.of(List.copyOf(audits), audits.size(), page, size);
    }

    @Override
    public long countBefore(LocalDateTime cutoff) {
        return 0;
    }

    @Override
    public long deleteBefore(LocalDateTime cutoff) {
        return 0;
    }
}
