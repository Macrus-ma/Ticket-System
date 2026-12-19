package com.ticket.notification.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.domain.model.NotificationDeliveryStatus;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import com.ticket.notification.infrastructure.persistence.mapper.NotificationDeliveryMapper;
import com.ticket.notification.infrastructure.persistence.po.NotificationDeliveryPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class NotificationDeliveryRepositoryImpl implements NotificationDeliveryRepository {

    private final NotificationDeliveryMapper deliveries;

    @Override
    public void insert(NotificationDelivery delivery) {
        NotificationDeliveryPO po = new NotificationDeliveryPO();
        po.setId(delivery.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : delivery.id());
        po.setNotificationId(delivery.notificationId());
        po.setEventId(delivery.eventId());
        po.setUserId(delivery.userId());
        po.setChannel(delivery.channel().name());
        po.setRecipient(delivery.recipient());
        po.setTitle(delivery.title());
        po.setContent(delivery.content());
        po.setStatus(delivery.status().code());
        po.setAttempts(delivery.attempts());
        po.setNextRetryAt(delivery.nextRetryAt());
        po.setLastError(delivery.lastError());
        po.setSentAt(delivery.sentAt());
        po.setCreateTime(delivery.createTime() == null ? LocalDateTime.now() : delivery.createTime());
        deliveries.insert(po);
    }

    @Override
    public List<NotificationDelivery> findDue(LocalDateTime now, int limit) {
        return deliveries.findDue(now, limit).stream().map(this::toDomain).toList();
    }

    @Override
    public boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil) {
        return deliveries.claim(id, token, now, claimUntil) > 0;
    }

    @Override
    public boolean updateRecipient(Long id, String token, String recipient) {
        return deliveries.updateRecipient(id, token, recipient) > 0;
    }

    @Override
    public void markSent(Long id, String token, int attempts, LocalDateTime sentAt) {
        deliveries.markSent(id, token, attempts, sentAt);
    }

    @Override
    public void markRetry(Long id, String token, int attempts, LocalDateTime nextRetryAt, String lastError) {
        deliveries.markRetry(id, token, attempts, nextRetryAt, lastError);
    }

    @Override
    public void markFailed(Long id, String token, int attempts, String lastError) {
        deliveries.markFailed(id, token, attempts, lastError);
    }

    @Override
    public void markCancelled(Long id, String token, String reason) {
        deliveries.markCancelled(id, token, reason);
    }

    @Override
    public PageResult<NotificationDelivery> pageFailed(int page, int size) {
        LambdaQueryWrapper<NotificationDeliveryPO> wrapper = Wrappers.<NotificationDeliveryPO>lambdaQuery()
                .eq(NotificationDeliveryPO::getStatus, NotificationDeliveryStatus.FAILED.code())
                .orderByDesc(NotificationDeliveryPO::getCreateTime)
                .orderByDesc(NotificationDeliveryPO::getId);
        Page<NotificationDeliveryPO> result = deliveries.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(result.getRecords().stream().map(this::toDomain).toList(),
                result.getTotal(), page, size);
    }

    @Override
    public Optional<NotificationDelivery> findById(Long id) {
        return Optional.ofNullable(deliveries.selectById(id)).map(this::toDomain);
    }

    @Override
    public boolean retryFailed(Long id, LocalDateTime now) {
        return deliveries.retryFailed(id, now) > 0;
    }

    @Override
    public long countByStatus(NotificationDeliveryStatus status) {
        return deliveries.selectCount(Wrappers.<NotificationDeliveryPO>lambdaQuery().
                eq(NotificationDeliveryPO::getStatus, status.code()));
    }

    @Override
    public long countExpired(NotificationDeliveryStatus status, LocalDateTime cutoff) {
        return switch (status) {
            case SENT -> deliveries.countSentBefore(cutoff);
            case CANCELLED -> deliveries.countCancelledBefore(cutoff);
            default -> 0L;
        };
    }

    @Override
    public long deleteExpired(NotificationDeliveryStatus status, LocalDateTime cutoff) {
        return switch (status) {
            case SENT -> deliveries.deleteSentBefore(cutoff);
            case CANCELLED -> deliveries.deleteCancelledBefore(cutoff);
            default -> 0L;
        };
    }

    private NotificationDelivery toDomain(NotificationDeliveryPO po) {
        return new NotificationDelivery(
                po.getId(),
                po.getNotificationId(),
                po.getEventId(),
                po.getUserId(),
                DeliveryChannel.valueOf(po.getChannel()),
                po.getRecipient(),
                po.getTitle(),
                po.getContent(),
                NotificationDeliveryStatus.fromCode(po.getStatus()),
                po.getAttempts() == null ? 0 : po.getAttempts(),
                po.getNextRetryAt(),
                po.getLastError(),
                po.getSentAt(),
                po.getCreateTime());
    }
}
