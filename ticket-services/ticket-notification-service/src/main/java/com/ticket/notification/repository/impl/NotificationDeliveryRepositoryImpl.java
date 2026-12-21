package com.ticket.notification.repository.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.common.core.api.PageResult;
import com.ticket.notification.entity.NotificationDelivery;
import com.ticket.notification.enums.NotificationDeliveryStatus;
import com.ticket.notification.mapper.NotificationDeliveryMapper;
import com.ticket.notification.repository.NotificationDeliveryRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public class NotificationDeliveryRepositoryImpl extends ServiceImpl<NotificationDeliveryMapper, NotificationDelivery>
        implements NotificationDeliveryRepository {

    @Override
    public List<NotificationDelivery> findDue(LocalDateTime now, int limit) {
        return baseMapper.findDue(now, limit);
    }

    @Override
    public boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil) {
        return baseMapper.claim(id, token, now, claimUntil) > 0;
    }

    @Override
    public boolean updateRecipient(Long id, String token, String recipient) {
        return baseMapper.updateRecipient(id, token, recipient) > 0;
    }

    @Override
    public void markSent(Long id, String token, int attempts, LocalDateTime sentAt) {
        baseMapper.markSent(id, token, attempts, sentAt);
    }

    @Override
    public void markRetry(Long id, String token, int attempts, LocalDateTime nextRetryAt, String lastError) {
        baseMapper.markRetry(id, token, attempts, nextRetryAt, lastError);
    }

    @Override
    public void markFailed(Long id, String token, int attempts, String lastError) {
        baseMapper.markFailed(id, token, attempts, lastError);
    }

    @Override
    public void markCancelled(Long id, String token, String reason) {
        baseMapper.markCancelled(id, token, reason);
    }

    @Override
    public PageResult<NotificationDelivery> pageFailed(int page, int size) {
        LambdaQueryWrapper<NotificationDelivery> wrapper = Wrappers.<NotificationDelivery>lambdaQuery().
                eq(NotificationDelivery::getStatus, NotificationDeliveryStatus.FAILED).
                orderByDesc(NotificationDelivery::getCreateTime).
                orderByDesc(NotificationDelivery::getId);
        Page<NotificationDelivery> result = baseMapper.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(result.getRecords(), result.getTotal(), page, size);
    }

    @Override
    public boolean retryFailed(Long id, LocalDateTime now) {
        return baseMapper.retryFailed(id, now) > 0;
    }

    @Override
    public long countByStatus(NotificationDeliveryStatus status) {
        return baseMapper.selectCount(Wrappers.<NotificationDelivery>lambdaQuery().
                eq(NotificationDelivery::getStatus, status));
    }

    @Override
    public long countExpired(NotificationDeliveryStatus status, LocalDateTime cutoff) {
        return switch (status) {
            case SENT -> baseMapper.countSentBefore(cutoff);
            case CANCELLED -> baseMapper.countCancelledBefore(cutoff);
            default -> 0L;
        };
    }

    @Override
    public long deleteExpired(NotificationDeliveryStatus status, LocalDateTime cutoff) {
        return switch (status) {
            case SENT -> baseMapper.deleteSentBefore(cutoff);
            case CANCELLED -> baseMapper.deleteCancelledBefore(cutoff);
            default -> 0L;
        };
    }
}
