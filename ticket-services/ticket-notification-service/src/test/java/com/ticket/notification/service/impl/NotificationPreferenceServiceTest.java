package com.ticket.notification.service.impl;

import com.ticket.notification.channel.DeliveryChannel;
import com.ticket.notification.entity.NotificationPreference;
import com.ticket.notification.enums.NotificationAuditAction;
import com.ticket.notification.repository.NotificationPreferenceRepository;
import com.ticket.notification.rule.NotificationPreferencePolicy;
import com.ticket.notification.service.NotificationPreferenceService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationPreferenceServiceTest {

    private final FakePreferenceRepository repository = new FakePreferenceRepository();
    private final InMemoryNotificationAuditRepository auditRepository = new InMemoryNotificationAuditRepository();
    private final NotificationPreferenceService service = new NotificationPreferenceServiceImpl(
            repository, new NotificationAuditServiceImpl(auditRepository));

    @Test
    @DisplayName("没有保存记录时默认邮件和短信都开启")
    void defaultsToBothChannels() {
        NotificationPreference preference = service.get(7L);

        assertThat(preference.isEmailEnabled()).isTrue();
        assertThat(preference.isSmsEnabled()).isTrue();
        assertThat(NotificationPreferencePolicy.allows(preference, DeliveryChannel.EMAIL)).isTrue();
        assertThat(NotificationPreferencePolicy.allows(preference, DeliveryChannel.SMS)).isTrue();
    }

    @Test
    @DisplayName("首次保存插入偏好，再次保存复用原记录并更新时间")
    void upsertsAndReusesRecord() {
        NotificationPreference first = service.update(7L, true, false);
        assertThat(first.getId()).isNull();
        assertThat(first.isEmailEnabled()).isTrue();
        assertThat(first.isSmsEnabled()).isFalse();

        LocalDateTime createdAt = LocalDateTime.now().minusDays(1);
        repository.preference = NotificationPreference.builder().
                id(5L).
                userId(7L).
                emailEnabled(true).
                smsEnabled(false).
                createTime(createdAt).
                updateTime(createdAt).
                build();
        NotificationPreference updated = service.update(7L, false, true);
        assertThat(updated.getId()).isEqualTo(5L);
        assertThat(updated.isEmailEnabled()).isFalse();
        assertThat(updated.isSmsEnabled()).isTrue();
        assertThat(updated.getCreateTime()).isEqualTo(createdAt);
        assertThat(auditRepository.audits).hasSize(2);
        assertThat(auditRepository.audits).allMatch(record ->
                record.getAction() == NotificationAuditAction.PREFERENCE_UPDATE &&
                        record.getOperatorId().equals(7L));
        assertThat(auditRepository.audits.getFirst().getBeforeState()).
                isEqualTo("emailEnabled=true,smsEnabled=true");
        assertThat(auditRepository.audits.getFirst().getAfterState()).
                isEqualTo("emailEnabled=true,smsEnabled=false");
    }

    private static final class FakePreferenceRepository extends NotificationTestRepositorySupport<NotificationPreference>
            implements NotificationPreferenceRepository {

        private NotificationPreference preference;

        @Override
        public Optional<NotificationPreference> findByUserId(Long userId) {
            return Optional.ofNullable(preference);
        }

        @Override
        public void upsert(NotificationPreference preference) {
            this.preference = NotificationPreference.builder().
                    id(5L).
                    userId(preference.getUserId()).
                    emailEnabled(preference.isEmailEnabled()).
                    smsEnabled(preference.isSmsEnabled()).
                    createTime(preference.getCreateTime()).
                    updateTime(preference.getUpdateTime()).
                    build();
        }
    }
}
