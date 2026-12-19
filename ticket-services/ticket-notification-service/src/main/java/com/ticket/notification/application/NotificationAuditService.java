package com.ticket.notification.application;

import com.ticket.common.core.api.PageResult;
import com.ticket.notification.domain.model.NotificationAudit;
import com.ticket.notification.domain.model.NotificationAuditAction;
import com.ticket.notification.domain.model.NotificationAuditResult;
import com.ticket.notification.domain.model.NotificationAuditTargetType;
import com.ticket.notification.domain.repository.NotificationAuditRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 通知管理审计写入与查询。
 * 成功审计加入业务事务，与业务状态同成同败；拒绝/失败审计使用独立事务，
 * 因为此时业务事务会回滚，审计必须保留。
 */
@Service
@RequiredArgsConstructor
public class NotificationAuditService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_DETAIL_LENGTH = 500;
    private static final int MAX_STATE_LENGTH = 128;
    private static final int MAX_TARGET_LENGTH = 128;

    private final NotificationAuditRepository audits;

    @Transactional(propagation = Propagation.REQUIRED, rollbackFor = Exception.class)
    public void recordSuccess(NotificationAuditAction action, NotificationAuditTargetType targetType,
                              String targetId, Long operatorId, String beforeState, String afterState,
                              String detail) {
        record(action, targetType, targetId, operatorId, NotificationAuditResult.SUCCESS,
                beforeState, afterState, detail);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void recordFailure(NotificationAuditAction action, NotificationAuditTargetType targetType,
                              String targetId, Long operatorId, String beforeState, String afterState,
                              NotificationAuditResult result, String detail) {
        record(action, targetType, targetId, operatorId, result, beforeState, afterState, detail);
    }

    @Transactional(readOnly = true)
    public PageResult<NotificationAudit> page(int page, int size, NotificationAuditAction action,
                                              NotificationAuditResult result, Long operatorId) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        return audits.page(safePage, safeSize, action, result, operatorId);
    }

    private void record(NotificationAuditAction action, NotificationAuditTargetType targetType,
                        String targetId, Long operatorId, NotificationAuditResult result,
                        String beforeState, String afterState, String detail) {
        audits.insert(new NotificationAudit(
                null,
                operatorId,
                action,
                targetType,
                limit(targetId, MAX_TARGET_LENGTH),
                result,
                limit(beforeState, MAX_STATE_LENGTH),
                limit(afterState, MAX_STATE_LENGTH),
                limit(detail, MAX_DETAIL_LENGTH),
                LocalDateTime.now()));
    }

    private String limit(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
