package com.ticket.notification.application;

import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.api.notification.event.NotificationEventType;
import com.ticket.common.core.api.PageResult;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.model.NotificationContent;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.domain.model.NotificationDeliveryStatus;
import com.ticket.notification.domain.model.NotificationPreference;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import com.ticket.notification.domain.repository.NotificationPreferenceRepository;
import com.ticket.notification.infrastructure.config.NotificationChannelProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationDeliveryServiceTest {

    private final FakeDeliveryRepository deliveries = new FakeDeliveryRepository();
    private final FakePreferenceRepository preferences = new FakePreferenceRepository();
    private final NotificationDeliveryService service = new NotificationDeliveryService(
            deliveries,
            new NotificationChannelRouter(new NotificationChannelProperties()),
            new NotificationRecipientResolver(new NotificationChannelProperties(), userId -> null),
            new NotificationPreferenceService(preferences,
                    new NotificationAuditService(new InMemoryNotificationAuditRepository())));

    @Test
    @DisplayName("未保存偏好时默认同时创建邮件和短信任务")
    void createsBothChannelsByDefault() {
        service.createForEvent(event(), content(), 99L, LocalDateTime.now());

        assertThat(deliveries.inserted).extracting(NotificationDelivery::channel)
                .containsExactlyInAnyOrder(DeliveryChannel.EMAIL, DeliveryChannel.SMS);
        assertThat(deliveries.inserted).allMatch(delivery -> delivery.notificationId().equals(99L));
    }

    @Test
    @DisplayName("用户关闭短信后只创建邮件任务，站内信创建不受影响")
    void skipsDisabledChannel() {
        preferences.preference = new NotificationPreference(1L, 7L, true, false,
                LocalDateTime.now(), LocalDateTime.now());

        service.createForEvent(event(), content(), 99L, LocalDateTime.now());

        assertThat(deliveries.inserted).extracting(NotificationDelivery::channel)
                .containsExactly(DeliveryChannel.EMAIL);
    }

    @Test
    @DisplayName("用户关闭全部站外渠道时不创建投递任务")
    void skipsAllDisabledChannels() {
        preferences.preference = new NotificationPreference(1L, 7L, false, false,
                LocalDateTime.now(), LocalDateTime.now());

        service.createForEvent(event(), content(), 99L, LocalDateTime.now());

        assertThat(deliveries.inserted).isEmpty();
    }

    private NotificationEvent event() {
        return new NotificationEvent("TICKET_ISSUED:ORD-1", NotificationEventType.TICKET_ISSUED,
                7L, "ORD-1", LocalDateTime.now(), null);
    }

    private NotificationContent content() {
        return new NotificationContent("出票成功", "订单 ORD-1 已出票", "ORD-1");
    }

    private static final class FakePreferenceRepository implements NotificationPreferenceRepository {

        private NotificationPreference preference;

        @Override
        public Optional<NotificationPreference> findByUserId(Long userId) {
            return Optional.ofNullable(preference);
        }

        @Override
        public void upsert(NotificationPreference preference) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakeDeliveryRepository implements NotificationDeliveryRepository {

        private final List<NotificationDelivery> inserted = new ArrayList<>();

        @Override
        public void insert(NotificationDelivery delivery) {
            inserted.add(delivery);
        }

        @Override
        public List<NotificationDelivery> findDue(LocalDateTime now, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean updateRecipient(Long id, String token, String recipient) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markSent(Long id, String token, int attempts, LocalDateTime sentAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markRetry(Long id, String token, int attempts, LocalDateTime nextRetryAt, String lastError) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markFailed(Long id, String token, int attempts, String lastError) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markCancelled(Long id, String token, String reason) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PageResult<NotificationDelivery> pageFailed(int page, int size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<NotificationDelivery> findById(Long id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean retryFailed(Long id, LocalDateTime now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public long countByStatus(NotificationDeliveryStatus status) {
            return 0;
        }

        @Override
        public long countExpired(NotificationDeliveryStatus status, LocalDateTime cutoff) {
            return 0;
        }

        @Override
        public long deleteExpired(NotificationDeliveryStatus status, LocalDateTime cutoff) {
            return 0;
        }
    }
}
