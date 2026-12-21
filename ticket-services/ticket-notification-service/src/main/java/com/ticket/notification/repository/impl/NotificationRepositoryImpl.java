package com.ticket.notification.repository.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.common.core.api.PageResult;
import com.ticket.notification.entity.Notification;
import com.ticket.notification.mapper.NotificationMapper;
import com.ticket.notification.repository.NotificationRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;

@Repository
public class NotificationRepositoryImpl extends ServiceImpl<NotificationMapper, Notification>
        implements NotificationRepository {

    @Override
    public boolean existsByEventId(String eventId) {
        return baseMapper.selectCount(Wrappers.<Notification>lambdaQuery().
                eq(Notification::getEventId, eventId)) > 0;
    }

    @Override
    public PageResult<Notification> pageByUser(Long userId, int page, int size) {
        LambdaQueryWrapper<Notification> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(Notification::getUserId, userId).
                orderByDesc(Notification::getCreateTime).
                orderByDesc(Notification::getId);
        Page<Notification> result = baseMapper.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(result.getRecords(), result.getTotal(), page, size);
    }

    @Override
    public long countUnread(Long userId) {
        return baseMapper.selectCount(Wrappers.<Notification>lambdaQuery().
                eq(Notification::getUserId, userId).
                isNull(Notification::getReadAt));
    }

    @Override
    public int markRead(Long id, Long userId, LocalDateTime readAt) {
        return baseMapper.update(null, Wrappers.<Notification>lambdaUpdate().
                eq(Notification::getId, id).
                eq(Notification::getUserId, userId).
                isNull(Notification::getReadAt).
                set(Notification::getReadAt, readAt));
    }

    @Override
    public int markAllRead(Long userId, LocalDateTime readAt) {
        return baseMapper.update(null, Wrappers.<Notification>lambdaUpdate().
                eq(Notification::getUserId, userId).
                isNull(Notification::getReadAt).
                set(Notification::getReadAt, readAt));
    }

    @Override
    public long countReadBefore(LocalDateTime cutoff) {
        return baseMapper.selectCount(Wrappers.<Notification>lambdaQuery().
                isNotNull(Notification::getReadAt).
                lt(Notification::getReadAt, cutoff));
    }

    @Override
    public long deleteReadBefore(LocalDateTime cutoff) {
        return baseMapper.delete(Wrappers.<Notification>lambdaQuery().
                isNotNull(Notification::getReadAt).
                lt(Notification::getReadAt, cutoff));
    }
}
