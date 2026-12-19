package com.ticket.notification.domain.repository;

import com.ticket.common.core.api.PageResult;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.domain.model.NotificationDeliveryStatus;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface NotificationDeliveryRepository {

    void insert(NotificationDelivery delivery);

    List<NotificationDelivery> findDue(LocalDateTime now, int limit);

    boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil);

    /**
     * SMTP 投递前解析真实邮箱后回写快照。条件更新保留抢占令牌，
     * 避免已失去租约的实例覆盖其他实例的任务。
     */
    boolean updateRecipient(Long id, String token, String recipient);

    void markSent(Long id, String token, int attempts, LocalDateTime sentAt);

    void markRetry(Long id, String token, int attempts, LocalDateTime nextRetryAt, String lastError);

    void markFailed(Long id, String token, int attempts, String lastError);

    /**
     * 抢占后发送前发现用户已关闭该渠道：取消当前任务，不再调用渠道；
     * 条件中保留 claim token，避免取消其他实例已重新抢占的任务。
     */
    void markCancelled(Long id, String token, String reason);

    /**
     * 管理端只查看最终失败的投递，按创建时间倒序分页。
     */
    PageResult<NotificationDelivery> pageFailed(int page, int size);

    Optional<NotificationDelivery> findById(Long id);

    /**
     * 仅允许把最终失败记录重置为待投递；条件更新保证已被重试或已成功的记录不会被重复重置。
     */
    boolean retryFailed(Long id, LocalDateTime now);

    long countByStatus(NotificationDeliveryStatus status);

    /**
     * 仅支持 SENT/CANCELLED；其他状态返回 0，避免误删待投递或最终失败任务。
     */
    long countExpired(NotificationDeliveryStatus status, LocalDateTime cutoff);

    long deleteExpired(NotificationDeliveryStatus status, LocalDateTime cutoff);
}
