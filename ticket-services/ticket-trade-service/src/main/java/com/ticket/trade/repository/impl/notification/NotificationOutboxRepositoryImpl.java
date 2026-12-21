package com.ticket.trade.repository.impl.notification;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.trade.entity.notification.NotificationOutboxEvent;
import com.ticket.trade.enums.notification.NotificationOutboxStatus;
import com.ticket.trade.mapper.notification.NotificationOutboxMapper;
import com.ticket.trade.repository.notification.NotificationOutboxRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public class NotificationOutboxRepositoryImpl extends ServiceImpl<NotificationOutboxMapper, NotificationOutboxEvent>
        implements NotificationOutboxRepository {

    @Override
    public boolean existsByEventId(String eventId) {
        return baseMapper.selectCount(Wrappers.<NotificationOutboxEvent>lambdaQuery().
                eq(NotificationOutboxEvent::getEventId, eventId)) > 0;
    }

    @Override
    public List<NotificationOutboxEvent> findDue(LocalDateTime now, int limit) {
        return baseMapper.findDue(now, limit);
    }

    @Override
    public boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil) {
        return baseMapper.claim(id, token, now, claimUntil) > 0;
    }

    @Override
    public boolean markSent(Long id, String token, LocalDateTime sentAt) {
        return baseMapper.markSent(id, token, sentAt) > 0;
    }

    @Override
    public boolean markRetry(Long id, String token, LocalDateTime nextRetryAt, String lastError) {
        return baseMapper.markRetry(id, token, nextRetryAt, lastError) > 0;
    }

    @Override
    public long countPending() {
        return baseMapper.selectCount(Wrappers.<NotificationOutboxEvent>lambdaQuery().
                eq(NotificationOutboxEvent::getStatus, NotificationOutboxStatus.PENDING));
    }

    @Override
    public LocalDateTime findOldestPendingCreateTime() {
        NotificationOutboxEvent oldest = baseMapper.selectOne(Wrappers.<NotificationOutboxEvent>lambdaQuery().
                select(NotificationOutboxEvent::getCreateTime).
                eq(NotificationOutboxEvent::getStatus, NotificationOutboxStatus.PENDING).
                orderByAsc(NotificationOutboxEvent::getCreateTime).
                last("LIMIT 1"));
        return oldest == null ? null : oldest.getCreateTime();
    }

    @Override
    public long countSentBefore(LocalDateTime cutoff) {
        return baseMapper.selectCount(Wrappers.<NotificationOutboxEvent>lambdaQuery().
                eq(NotificationOutboxEvent::getStatus, NotificationOutboxStatus.SENT).
                lt(NotificationOutboxEvent::getSentAt, cutoff));
    }

    @Override
    public long deleteSentBefore(LocalDateTime cutoff) {
        return baseMapper.delete(Wrappers.<NotificationOutboxEvent>lambdaQuery().
                eq(NotificationOutboxEvent::getStatus, NotificationOutboxStatus.SENT).
                lt(NotificationOutboxEvent::getSentAt, cutoff));
    }
}
