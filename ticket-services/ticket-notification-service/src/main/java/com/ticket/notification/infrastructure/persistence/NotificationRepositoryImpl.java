package com.ticket.notification.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.api.notification.event.NotificationEventType;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.notification.domain.model.Notification;
import com.ticket.notification.domain.repository.NotificationRepository;
import com.ticket.notification.infrastructure.persistence.mapper.NotificationMapper;
import com.ticket.notification.infrastructure.persistence.po.NotificationPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class NotificationRepositoryImpl implements NotificationRepository {

    private final NotificationMapper notifications;

    @Override
    public void insert(Notification notification) {
        NotificationPO po = new NotificationPO();
        po.setId(notification.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : notification.id());
        po.setEventId(notification.eventId());
        po.setUserId(notification.userId());
        po.setType(notification.type().name());
        po.setTitle(notification.title());
        po.setContent(notification.content());
        po.setOrderNumber(notification.orderNumber());
        po.setBizNo(notification.bizNo());
        po.setOccurredAt(notification.occurredAt());
        po.setReadAt(notification.readAt());
        po.setCreateTime(notification.createTime() == null ? LocalDateTime.now() : notification.createTime());
        notifications.insert(po);
    }

    @Override
    public boolean existsByEventId(String eventId) {
        return notifications.selectCount(Wrappers.<NotificationPO>lambdaQuery().
                eq(NotificationPO::getEventId, eventId)) > 0;
    }

    @Override
    public PageResult<Notification> pageByUser(Long userId, int page, int size) {
        LambdaQueryWrapper<NotificationPO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(NotificationPO::getUserId, userId).
                orderByDesc(NotificationPO::getCreateTime).
                orderByDesc(NotificationPO::getId);
        Page<NotificationPO> result = notifications.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(result.getRecords().stream().map(this::toDomain).toList(),
                result.getTotal(), page, size);
    }

    @Override
    public long countUnread(Long userId) {
        return notifications.selectCount(Wrappers.<NotificationPO>lambdaQuery().
                eq(NotificationPO::getUserId, userId).
                isNull(NotificationPO::getReadAt));
    }

    @Override
    public Optional<Notification> findById(Long id) {
        return Optional.ofNullable(notifications.selectById(id)).map(this::toDomain);
    }

    @Override
    public int markRead(Long id, Long userId, LocalDateTime readAt) {
        return notifications.update(null, Wrappers.<NotificationPO>lambdaUpdate().
                eq(NotificationPO::getId, id).
                eq(NotificationPO::getUserId, userId).
                isNull(NotificationPO::getReadAt).
                set(NotificationPO::getReadAt, readAt));
    }

    @Override
    public int markAllRead(Long userId, LocalDateTime readAt) {
        return notifications.update(null, Wrappers.<NotificationPO>lambdaUpdate().
                eq(NotificationPO::getUserId, userId).
                isNull(NotificationPO::getReadAt).
                set(NotificationPO::getReadAt, readAt));
    }

    @Override
    public long countReadBefore(LocalDateTime cutoff) {
        return notifications.selectCount(Wrappers.<NotificationPO>lambdaQuery().
                isNotNull(NotificationPO::getReadAt).
                lt(NotificationPO::getReadAt, cutoff));
    }

    @Override
    public long deleteReadBefore(LocalDateTime cutoff) {
        return notifications.delete(Wrappers.<NotificationPO>lambdaQuery().
                isNotNull(NotificationPO::getReadAt).
                lt(NotificationPO::getReadAt, cutoff));
    }

    private Notification toDomain(NotificationPO po) {
        return new Notification(
                po.getId(),
                po.getEventId(),
                po.getUserId(),
                NotificationEventType.valueOf(po.getType()),
                po.getTitle(),
                po.getContent(),
                po.getOrderNumber(),
                po.getBizNo(),
                po.getOccurredAt(),
                po.getReadAt(),
                po.getCreateTime());
    }
}
