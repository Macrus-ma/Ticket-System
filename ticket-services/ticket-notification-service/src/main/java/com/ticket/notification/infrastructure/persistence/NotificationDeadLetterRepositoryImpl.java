package com.ticket.notification.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.notification.domain.model.NotificationDeadLetter;
import com.ticket.notification.domain.model.NotificationDeadLetterStatus;
import com.ticket.notification.domain.repository.NotificationDeadLetterRepository;
import com.ticket.notification.infrastructure.persistence.mapper.NotificationDeadLetterMapper;
import com.ticket.notification.infrastructure.persistence.po.NotificationDeadLetterPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class NotificationDeadLetterRepositoryImpl implements NotificationDeadLetterRepository {

    private final NotificationDeadLetterMapper deadLetters;

    @Override
    public void upsert(NotificationDeadLetter deadLetter) {
        NotificationDeadLetterPO po = new NotificationDeadLetterPO();
        po.setId(deadLetter.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : deadLetter.id());
        po.setEventId(deadLetter.eventId());
        po.setEventType(deadLetter.eventType());
        po.setOrderNumber(deadLetter.orderNumber());
        po.setUserId(deadLetter.userId());
        po.setMessageJson(deadLetter.messageJson());
        po.setErrorMessage(deadLetter.errorMessage());
        po.setAttempts(deadLetter.attempts());
        po.setStatus(deadLetter.status().code());
        po.setReplayCount(deadLetter.replayCount());
        po.setLastReplayedAt(deadLetter.lastReplayedAt());
        po.setCreateTime(deadLetter.createTime() == null ? LocalDateTime.now() : deadLetter.createTime());
        deadLetters.upsert(po);
    }

    @Override
    public Optional<NotificationDeadLetter> findById(Long id) {
        return Optional.ofNullable(deadLetters.selectById(id)).map(this::toDomain);
    }

    @Override
    public PageResult<NotificationDeadLetter> page(int page, int size) {
        LambdaQueryWrapper<NotificationDeadLetterPO> wrapper = Wrappers.lambdaQuery();
        wrapper.orderByAsc(NotificationDeadLetterPO::getStatus).
                orderByDesc(NotificationDeadLetterPO::getCreateTime).
                orderByDesc(NotificationDeadLetterPO::getId);
        Page<NotificationDeadLetterPO> result = deadLetters.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(result.getRecords().stream().map(this::toDomain).toList(),
                result.getTotal(), page, size);
    }

    @Override
    public int markReplayed(Long id, int expectedAttempts, LocalDateTime replayedAt) {
        return deadLetters.markReplayed(id, expectedAttempts, replayedAt);
    }

    @Override
    public long countPending() {
        return deadLetters.selectCount(Wrappers.<NotificationDeadLetterPO>lambdaQuery().
                eq(NotificationDeadLetterPO::getStatus, NotificationDeadLetterStatus.PENDING.code()));
    }

    @Override
    public long countReplayedBefore(LocalDateTime cutoff) {
        return deadLetters.selectCount(Wrappers.<NotificationDeadLetterPO>lambdaQuery().
                eq(NotificationDeadLetterPO::getStatus, NotificationDeadLetterStatus.REPLAYED.code()).
                lt(NotificationDeadLetterPO::getLastReplayedAt, cutoff));
    }

    @Override
    public long deleteReplayedBefore(LocalDateTime cutoff) {
        return deadLetters.delete(Wrappers.<NotificationDeadLetterPO>lambdaQuery().
                eq(NotificationDeadLetterPO::getStatus, NotificationDeadLetterStatus.REPLAYED.code()).
                lt(NotificationDeadLetterPO::getLastReplayedAt, cutoff));
    }

    private NotificationDeadLetter toDomain(NotificationDeadLetterPO po) {
        return new NotificationDeadLetter(
                po.getId(),
                po.getEventId(),
                po.getEventType(),
                po.getOrderNumber(),
                po.getUserId(),
                po.getMessageJson(),
                po.getErrorMessage(),
                po.getAttempts() == null ? 0 : po.getAttempts(),
                NotificationDeadLetterStatus.fromCode(po.getStatus()),
                po.getReplayCount() == null ? 0 : po.getReplayCount(),
                po.getLastReplayedAt(),
                po.getCreateTime());
    }
}
