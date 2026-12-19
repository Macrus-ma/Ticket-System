package com.ticket.notification.application;

import com.ticket.notification.application.support.NotificationChannelRegistry;
import com.ticket.notification.application.support.NotificationMetrics;
import com.ticket.common.core.api.PageResult;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.channel.NotificationChannel;
import com.ticket.notification.domain.channel.NotificationChannelMessage;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.domain.model.NotificationDeliveryStatus;
import com.ticket.notification.domain.model.NotificationPreference;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import com.ticket.notification.domain.repository.NotificationPreferenceRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationDeliveryDispatcherTest {

    private final FakeDeliveryRepository repository = new FakeDeliveryRepository();
    private final FakePreferenceRepository preferences = new FakePreferenceRepository();

    @Test
    @DisplayName("渠道发送成功后标记已投递并累计尝试次数")
    void marksSentAfterChannelAccepts() {
        repository.events.add(delivery());
        RecordingChannel channel = new RecordingChannel(false);
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 3);

        dispatcher.dispatch();

        assertThat(channel.sent).hasSize(1);
        assertThat(channel.sent.getFirst().recipient()).isEqualTo("user7@mock.tickets.local");
        NotificationDelivery delivery = repository.events.getFirst();
        assertThat(delivery.status()).isEqualTo(NotificationDeliveryStatus.SENT);
        assertThat(delivery.attempts()).isEqualTo(1);
        assertThat(delivery.sentAt()).isNotNull();
    }

    @Test
    @DisplayName("渠道失败时保留待投递并按退避延期")
    void retriesAfterChannelFailure() {
        repository.events.add(delivery());
        RecordingChannel channel = new RecordingChannel(true);
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 3);

        dispatcher.dispatch();

        assertThat(channel.sent).hasSize(1);
        NotificationDelivery delivery = repository.events.getFirst();
        assertThat(delivery.status()).isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(delivery.attempts()).isEqualTo(1);
        assertThat(delivery.lastError()).contains("channel down");
        assertThat(delivery.nextRetryAt()).isAfter(LocalDateTime.now());
    }

    @Test
    @DisplayName("达到最大尝试次数后进入最终失败")
    void failsAfterMaxAttempts() {
        repository.events.add(delivery());
        RecordingChannel channel = new RecordingChannel(true);
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 1);

        dispatcher.dispatch();

        assertThat(repository.events.getFirst().status()).isEqualTo(NotificationDeliveryStatus.FAILED);
        assertThat(repository.events.getFirst().attempts()).isEqualTo(1);
    }

    @Test
    @DisplayName("抢占失败时不重复发送")
    void skipsWhenClaimLost() {
        repository.events.add(delivery());
        repository.claimable = false;
        RecordingChannel channel = new RecordingChannel(false);
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 3);

        dispatcher.dispatch();

        assertThat(channel.sent).isEmpty();
        assertThat(repository.events.getFirst().status()).isEqualTo(NotificationDeliveryStatus.PENDING);
    }

    @Test
    @DisplayName("发送前发现用户关闭渠道时取消任务且不调用渠道")
    void cancelsWhenPreferenceDisabled() {
        repository.events.add(delivery());
        preferences.preference = new NotificationPreference(1L, 7L, false, true,
                LocalDateTime.now(), LocalDateTime.now());
        RecordingChannel channel = new RecordingChannel(false);
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 3);

        dispatcher.dispatch();

        assertThat(channel.sent).isEmpty();
        NotificationDelivery delivery = repository.events.getFirst();
        assertThat(delivery.status()).isEqualTo(NotificationDeliveryStatus.CANCELLED);
        assertThat(delivery.attempts()).isZero();
        assertThat(delivery.lastError()).contains("用户已关闭渠道");
    }

    private NotificationDeliveryDispatcher dispatcher(NotificationChannel channel, int maxAttempts) {
        return new NotificationDeliveryDispatcher(repository,
                new NotificationChannelRegistry(List.of(channel)),
                new NotificationMetrics(new SimpleMeterRegistry()),
                new NotificationPreferenceService(preferences),
                100, 30, maxAttempts, 2000, 30000);
    }

    private NotificationDelivery delivery() {
        LocalDateTime now = LocalDateTime.now().minusSeconds(1);
        return new NotificationDelivery(1L, 100L, "TICKET_ISSUED:ORD-1", 7L, DeliveryChannel.EMAIL,
                "user7@mock.tickets.local", "出票成功", "订单 ORD-1 已出票",
                NotificationDeliveryStatus.PENDING, 0, now, null, null, now);
    }

    private static final class RecordingChannel implements NotificationChannel {

        private final List<NotificationChannelMessage> sent = new ArrayList<>();

        private final boolean fail;

        private RecordingChannel(boolean fail) {
            this.fail = fail;
        }

        @Override
        public DeliveryChannel channel() {
            return DeliveryChannel.EMAIL;
        }

        @Override
        public void send(NotificationChannelMessage message) {
            sent.add(message);
            if (fail) {
                throw new IllegalStateException("channel down");
            }
        }
    }

    private static final class FakeDeliveryRepository implements NotificationDeliveryRepository {

        private final List<NotificationDelivery> events = new ArrayList<>();

        private boolean claimable = true;

        @Override
        public void insert(NotificationDelivery delivery) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<NotificationDelivery> findDue(LocalDateTime now, int limit) {
            return events.stream().filter(delivery -> delivery.status() == NotificationDeliveryStatus.PENDING).toList();
        }

        @Override
        public boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil) {
            return claimable;
        }

        @Override
        public void markSent(Long id, String token, int attempts, LocalDateTime sentAt) {
            replace(id, NotificationDeliveryStatus.SENT, attempts, null, null, sentAt);
        }

        @Override
        public void markRetry(Long id, String token, int attempts, LocalDateTime nextRetryAt, String lastError) {
            replace(id, NotificationDeliveryStatus.PENDING, attempts, nextRetryAt, lastError, null);
        }

        @Override
        public void markFailed(Long id, String token, int attempts, String lastError) {
            replace(id, NotificationDeliveryStatus.FAILED, attempts, null, lastError, null);
        }

        @Override
        public void markCancelled(Long id, String token, String reason) {
            for (int i = 0; i < events.size(); i++) {
                NotificationDelivery delivery = events.get(i);
                if (delivery.id().equals(id)) {
                    events.set(i, new NotificationDelivery(delivery.id(), delivery.notificationId(),
                            delivery.eventId(), delivery.userId(), delivery.channel(), delivery.recipient(),
                            delivery.title(), delivery.content(), NotificationDeliveryStatus.CANCELLED,
                            delivery.attempts(), delivery.nextRetryAt(), reason, delivery.sentAt(),
                            delivery.createTime()));
                }
            }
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

        private void replace(Long id, NotificationDeliveryStatus status, int attempts,
                             LocalDateTime nextRetryAt, String lastError, LocalDateTime sentAt) {
            for (int i = 0; i < events.size(); i++) {
                NotificationDelivery delivery = events.get(i);
                if (delivery.id().equals(id)) {
                    events.set(i, new NotificationDelivery(delivery.id(), delivery.notificationId(),
                            delivery.eventId(), delivery.userId(), delivery.channel(), delivery.recipient(),
                            delivery.title(), delivery.content(), status, attempts,
                            nextRetryAt == null ? delivery.nextRetryAt() : nextRetryAt,
                            lastError, sentAt, delivery.createTime()));
                }
            }
        }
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
}
