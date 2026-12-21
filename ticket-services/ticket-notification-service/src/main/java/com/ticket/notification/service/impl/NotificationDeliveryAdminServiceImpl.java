package com.ticket.notification.service.impl;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.notification.entity.NotificationDelivery;
import com.ticket.notification.enums.NotificationAuditAction;
import com.ticket.notification.enums.NotificationAuditResult;
import com.ticket.notification.enums.NotificationAuditTargetType;
import com.ticket.notification.enums.NotificationDeliveryStatus;
import com.ticket.notification.repository.NotificationDeliveryRepository;
import com.ticket.notification.service.NotificationAuditService;
import com.ticket.notification.service.NotificationDeliveryAdminService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 失败站外投递的运维查询与人工重试。
 * 重试只重置投递任务，由 dispatcher 异步执行；管理端请求不直接调用邮件/短信渠道。
 */
@Service
@RequiredArgsConstructor
public class NotificationDeliveryAdminServiceImpl implements NotificationDeliveryAdminService {

    private static final Logger log = LoggerFactory.getLogger(NotificationDeliveryAdminServiceImpl.class);

    private static final int MAX_PAGE_SIZE = 100;

    private final NotificationDeliveryRepository notificationDeliveryRepository;
    private final NotificationAuditService auditService;

    @Override
    @Transactional(readOnly = true)
    public PageResult<NotificationDelivery> pageFailed(int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        return notificationDeliveryRepository.pageFailed(safePage, safeSize);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void retry(Long id, Long operatorId) {
        String targetId = String.valueOf(id);
        String beforeState = null;
        try {
            NotificationDelivery delivery = notificationDeliveryRepository.getOptById(id).
                    orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "投递记录不存在"));
            beforeState = delivery.getStatus().name();
            if (delivery.getStatus() != NotificationDeliveryStatus.FAILED) {
                throw new BusinessException(ResultCode.CONFLICT, "仅最终失败的投递可以重试");
            }
            if (!notificationDeliveryRepository.retryFailed(id, LocalDateTime.now())) {
                // 并发管理员或自动调度改变了状态，刷新后由管理员决定是否继续操作
                throw new BusinessException(ResultCode.CONFLICT, "投递状态已变化，请刷新后重试");
            }
            auditService.recordSuccess(NotificationAuditAction.FAILED_DELIVERY_RETRY,
                    NotificationAuditTargetType.DELIVERY, targetId, operatorId,
                    beforeState, NotificationDeliveryStatus.PENDING.name(), "重置为待投递");
        } catch (BusinessException e) {
            recordAuditFailure(targetId, operatorId, beforeState, e.getMessage(), NotificationAuditResult.REJECTED);
            throw e;
        } catch (RuntimeException e) {
            recordAuditFailure(targetId, operatorId, beforeState, e.getMessage(), NotificationAuditResult.FAILED);
            throw e;
        }
    }

    private void recordAuditFailure(String targetId, Long operatorId, String beforeState, String detail,
                                    NotificationAuditResult result) {
        try {
            auditService.recordFailure(NotificationAuditAction.FAILED_DELIVERY_RETRY,
                    NotificationAuditTargetType.DELIVERY, targetId, operatorId,
                    beforeState, beforeState, result, detail);
        } catch (RuntimeException auditError) {
            log.error("记录失败投递重试审计失败 targetId={} operatorId={}", targetId, operatorId, auditError);
        }
    }
}
