package com.ticket.trade.notification.infrastructure.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.trade.notification.domain.model.NotificationOutboxEvent;
import com.ticket.trade.notification.domain.model.NotificationOutboxStatus;
import com.ticket.trade.notification.domain.repository.NotificationOutboxRepository;
import com.ticket.trade.notification.infrastructure.persistence.mapper.NotificationOutboxMapper;
import com.ticket.trade.notification.infrastructure.persistence.po.NotificationOutboxPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class NotificationOutboxRepositoryImpl implements NotificationOutboxRepository {

    private final NotificationOutboxMapper outbox;

    @Override
    public void insert(NotificationOutboxEvent event) {
        NotificationOutboxPO po = new NotificationOutboxPO();
        po.setId(event.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : event.id());
        po.setEventId(event.eventId());
        po.setEventType(event.eventType());
        po.setUserId(event.userId());
        po.setOrderNumber(event.orderNumber());
        po.setMessageJson(event.messageJson());
        po.setStatus(event.status().code());
        po.setAttempts(event.attempts());
        po.setNextRetryAt(event.nextRetryAt());
        po.setClaimToken(event.claimToken());
        po.setLastError(event.lastError());
        po.setCreateTime(event.createTime() == null ? LocalDateTime.now() : event.createTime());
        po.setSentAt(event.sentAt());
        outbox.insert(po);
    }

    @Override
    public boolean existsByEventId(String eventId) {
        return outbox.selectCount(Wrappers.<NotificationOutboxPO>lambdaQuery().
                eq(NotificationOutboxPO::getEventId, eventId)) > 0;
    }

    @Override
    public List<NotificationOutboxEvent> findDue(LocalDateTime now, int limit) {
        return outbox.findDue(now, limit).stream().map(this::toDomain).toList();
    }

    @Override
    public boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil) {
        return outbox.claim(id, token, now, claimUntil) > 0;
    }

    @Override
    public void markSent(Long id, String token, LocalDateTime sentAt) {
        outbox.markSent(id, token, sentAt);
    }

    @Override
    public void markRetry(Long id, String token, LocalDateTime nextRetryAt, String lastError) {
        outbox.markRetry(id, token, nextRetryAt, lastError);
    }

    @Override
    public long countPending() {
        return outbox.selectCount(Wrappers.<NotificationOutboxPO>lambdaQuery().
                eq(NotificationOutboxPO::getStatus, NotificationOutboxStatus.PENDING.code()));
    }

    @Override
    public LocalDateTime findOldestPendingCreateTime() {
        NotificationOutboxPO oldest = outbox.selectOne(Wrappers.<NotificationOutboxPO>lambdaQuery().
                select(NotificationOutboxPO::getCreateTime).
                eq(NotificationOutboxPO::getStatus, NotificationOutboxStatus.PENDING.code()).
                orderByAsc(NotificationOutboxPO::getCreateTime).
                last("LIMIT 1"));
        return oldest == null ? null : oldest.getCreateTime();
    }

    @Override
    public long countSentBefore(LocalDateTime cutoff) {
        return outbox.selectCount(Wrappers.<NotificationOutboxPO>lambdaQuery().
                eq(NotificationOutboxPO::getStatus, NotificationOutboxStatus.SENT.code()).
                lt(NotificationOutboxPO::getSentAt, cutoff));
    }

    @Override
    public long deleteSentBefore(LocalDateTime cutoff) {
        return outbox.delete(Wrappers.<NotificationOutboxPO>lambdaQuery().
                eq(NotificationOutboxPO::getStatus, NotificationOutboxStatus.SENT.code()).
                lt(NotificationOutboxPO::getSentAt, cutoff));
    }

    private NotificationOutboxEvent toDomain(NotificationOutboxPO po) {
        return new NotificationOutboxEvent(
                po.getId(),
                po.getEventId(),
                po.getEventType(),
                po.getUserId(),
                po.getOrderNumber(),
                po.getMessageJson(),
                NotificationOutboxStatus.fromCode(po.getStatus()),
                po.getAttempts() == null ? 0 : po.getAttempts(),
                po.getNextRetryAt(),
                po.getClaimToken(),
                po.getLastError(),
                po.getCreateTime(),
                po.getSentAt());
    }
}
