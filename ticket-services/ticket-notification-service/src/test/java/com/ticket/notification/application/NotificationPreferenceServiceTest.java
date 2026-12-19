package com.ticket.notification.application;

import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.model.NotificationPreference;
import com.ticket.notification.domain.model.NotificationAuditAction;
import com.ticket.notification.domain.repository.NotificationPreferenceRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationPreferenceServiceTest {

    private final FakePreferenceRepository repository = new FakePreferenceRepository();
    private final InMemoryNotificationAuditRepository auditRepository = new InMemoryNotificationAuditRepository();
    private final NotificationPreferenceService service = new NotificationPreferenceService(
            repository, new NotificationAuditService(auditRepository));

    @Test
    @DisplayName("没有保存记录时默认邮件和短信都开启")
    void defaultsToBothChannels() {
        NotificationPreference preference = service.get(7L);

        assertThat(preference.emailEnabled()).isTrue();
        assertThat(preference.smsEnabled()).isTrue();
        assertThat(preference.allows(DeliveryChannel.EMAIL)).isTrue();
        assertThat(preference.allows(DeliveryChannel.SMS)).isTrue();
    }

    @Test
    @DisplayName("首次保存插入偏好，再次保存复用原记录并更新时间")
    void upsertsAndReusesRecord() {
        NotificationPreference first = service.update(7L, true, false);
        assertThat(first.id()).isNull();
        assertThat(first.emailEnabled()).isTrue();
        assertThat(first.smsEnabled()).isFalse();

        LocalDateTime createdAt = LocalDateTime.now().minusDays(1);
        repository.preference = new NotificationPreference(5L, 7L, true, false, createdAt, createdAt);
        NotificationPreference updated = service.update(7L, false, true);
        assertThat(updated.id()).isEqualTo(5L);
        assertThat(updated.emailEnabled()).isFalse();
        assertThat(updated.smsEnabled()).isTrue();
        assertThat(updated.createTime()).isEqualTo(createdAt);
        assertThat(auditRepository.audits).hasSize(2);
        assertThat(auditRepository.audits).allMatch(record ->
                record.action() == NotificationAuditAction.PREFERENCE_UPDATE && record.operatorId().equals(7L));
        assertThat(auditRepository.audits.getFirst().beforeState()).isEqualTo("emailEnabled=true,smsEnabled=true");
        assertThat(auditRepository.audits.getFirst().afterState()).isEqualTo("emailEnabled=true,smsEnabled=false");
    }

    private static final class FakePreferenceRepository implements NotificationPreferenceRepository {

        private NotificationPreference preference;

        @Override
        public Optional<NotificationPreference> findByUserId(Long userId) {
            return Optional.ofNullable(preference);
        }

        @Override
        public void upsert(NotificationPreference preference) {
            this.preference = new NotificationPreference(5L, preference.userId(),
                    preference.emailEnabled(), preference.smsEnabled(),
                    preference.createTime(), preference.updateTime());
        }
    }
}
