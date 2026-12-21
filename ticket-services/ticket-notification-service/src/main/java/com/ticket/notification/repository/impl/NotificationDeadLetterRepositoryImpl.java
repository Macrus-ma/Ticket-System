package com.ticket.notification.repository.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.notification.entity.NotificationDeadLetter;
import com.ticket.notification.enums.NotificationDeadLetterStatus;
import com.ticket.notification.mapper.NotificationDeadLetterMapper;
import com.ticket.notification.repository.NotificationDeadLetterRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;

@Repository
public class NotificationDeadLetterRepositoryImpl extends ServiceImpl<NotificationDeadLetterMapper, NotificationDeadLetter>
        implements NotificationDeadLetterRepository {

    @Override
    public void upsert(NotificationDeadLetter deadLetter) {
        NotificationDeadLetter record = deadLetter;
        if (deadLetter.getId() == null) {
            record = deadLetter.toBuilder().id(SnowflakeIdGenerator.getInstance().nextId()).build();
        }
        if (deadLetter.getCreateTime() == null) {
            record = record.toBuilder().createTime(LocalDateTime.now()).build();
        }
        baseMapper.upsert(record);
    }

    @Override
    public PageResult<NotificationDeadLetter> page(int page, int size) {
        LambdaQueryWrapper<NotificationDeadLetter> wrapper = Wrappers.lambdaQuery();
        wrapper.orderByAsc(NotificationDeadLetter::getStatus).
                orderByDesc(NotificationDeadLetter::getCreateTime).
                orderByDesc(NotificationDeadLetter::getId);
        Page<NotificationDeadLetter> result = baseMapper.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(result.getRecords(), result.getTotal(), page, size);
    }

    @Override
    public int markReplayed(Long id, int expectedAttempts, LocalDateTime replayedAt) {
        return baseMapper.markReplayed(id, expectedAttempts, replayedAt);
    }

    @Override
    public long countPending() {
        return baseMapper.selectCount(Wrappers.<NotificationDeadLetter>lambdaQuery().
                eq(NotificationDeadLetter::getStatus, NotificationDeadLetterStatus.PENDING));
    }

    @Override
    public long countReplayedBefore(LocalDateTime cutoff) {
        return baseMapper.selectCount(Wrappers.<NotificationDeadLetter>lambdaQuery().
                eq(NotificationDeadLetter::getStatus, NotificationDeadLetterStatus.REPLAYED).
                lt(NotificationDeadLetter::getLastReplayedAt, cutoff));
    }

    @Override
    public long deleteReplayedBefore(LocalDateTime cutoff) {
        return baseMapper.delete(Wrappers.<NotificationDeadLetter>lambdaQuery().
                eq(NotificationDeadLetter::getStatus, NotificationDeadLetterStatus.REPLAYED).
                lt(NotificationDeadLetter::getLastReplayedAt, cutoff));
    }
}
