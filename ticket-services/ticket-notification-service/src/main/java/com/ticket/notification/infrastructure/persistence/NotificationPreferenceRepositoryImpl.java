package com.ticket.notification.infrastructure.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.notification.domain.model.NotificationPreference;
import com.ticket.notification.domain.repository.NotificationPreferenceRepository;
import com.ticket.notification.infrastructure.persistence.mapper.NotificationPreferenceMapper;
import com.ticket.notification.infrastructure.persistence.po.NotificationPreferencePO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class NotificationPreferenceRepositoryImpl implements NotificationPreferenceRepository {

    private final NotificationPreferenceMapper preferences;

    @Override
    public Optional<NotificationPreference> findByUserId(Long userId) {
        NotificationPreferencePO po = preferences.selectOne(Wrappers.<NotificationPreferencePO>lambdaQuery().
                eq(NotificationPreferencePO::getUserId, userId));
        return Optional.ofNullable(po).map(this::toDomain);
    }

    @Override
    public void upsert(NotificationPreference preference) {
        NotificationPreferencePO po = new NotificationPreferencePO();
        po.setId(preference.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : preference.id());
        po.setUserId(preference.userId());
        po.setEmailEnabled(preference.emailEnabled() ? 1 : 0);
        po.setSmsEnabled(preference.smsEnabled() ? 1 : 0);
        LocalDateTime now = LocalDateTime.now();
        po.setCreateTime(preference.createTime() == null ? now : preference.createTime());
        po.setUpdateTime(preference.updateTime() == null ? now : preference.updateTime());
        preferences.upsert(po);
    }

    private NotificationPreference toDomain(NotificationPreferencePO po) {
        return new NotificationPreference(
                po.getId(),
                po.getUserId(),
                po.getEmailEnabled() != null && po.getEmailEnabled() == 1,
                po.getSmsEnabled() != null && po.getSmsEnabled() == 1,
                po.getCreateTime(),
                po.getUpdateTime());
    }
}
