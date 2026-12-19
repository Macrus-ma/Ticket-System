package com.ticket.notification.application;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.domain.model.NotificationDeliveryStatus;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 失败站外投递的运维查询与人工重试。
 * 重试只重置投递任务，由 dispatcher 异步执行；管理端请求不直接调用邮件/短信渠道。
 */
@Service
@RequiredArgsConstructor
public class NotificationDeliveryAdminService {

    private static final int MAX_PAGE_SIZE = 100;

    private final NotificationDeliveryRepository deliveries;

    @Transactional(readOnly = true)
    public PageResult<NotificationDelivery> pageFailed(int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        return deliveries.pageFailed(safePage, safeSize);
    }

    @Transactional(rollbackFor = Exception.class)
    public void retry(Long id) {
        NotificationDelivery delivery = deliveries.findById(id).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "投递记录不存在"));
        if (delivery.status() != NotificationDeliveryStatus.FAILED) {
            throw new BusinessException(ResultCode.CONFLICT, "仅最终失败的投递可以重试");
        }
        if (!deliveries.retryFailed(id, LocalDateTime.now())) {
            // 并发管理员或自动调度改变了状态，刷新后由管理员决定是否继续操作
            throw new BusinessException(ResultCode.CONFLICT, "投递状态已变化，请刷新后重试");
        }
    }
}
