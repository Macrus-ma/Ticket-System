package com.ticket.notification.repository.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.notification.entity.NotificationPreference;
import com.ticket.notification.mapper.NotificationPreferenceMapper;
import com.ticket.notification.repository.NotificationPreferenceRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public class NotificationPreferenceRepositoryImpl extends ServiceImpl<NotificationPreferenceMapper, NotificationPreference>
        implements NotificationPreferenceRepository {

    @Override
    public Optional<NotificationPreference> findByUserId(Long userId) {
        return Optional.ofNullable(baseMapper.selectOne(Wrappers.<NotificationPreference>lambdaQuery().
                eq(NotificationPreference::getUserId, userId)));
    }

    @Override
    public void upsert(NotificationPreference preference) {
        NotificationPreference record = preference;
        if (preference.getId() == null) {
            record = preference.toBuilder().id(SnowflakeIdGenerator.getInstance().nextId()).build();
        }
        LocalDateTime now = LocalDateTime.now();
        if (preference.getCreateTime() == null) {
            record = record.toBuilder().createTime(now).build();
        }
        if (preference.getUpdateTime() == null) {
            record = record.toBuilder().updateTime(now).build();
        }
        baseMapper.upsert(record);
    }
}
