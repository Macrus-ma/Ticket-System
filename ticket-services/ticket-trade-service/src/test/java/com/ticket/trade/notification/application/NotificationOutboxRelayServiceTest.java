package com.ticket.trade.notification.application;

import com.ticket.trade.notification.application.port.NotificationEventPublisher;
import com.ticket.trade.notification.domain.model.NotificationOutboxEvent;
import com.ticket.trade.notification.domain.model.NotificationOutboxStatus;
import com.ticket.trade.notification.domain.repository.NotificationOutboxRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationOutboxRelayServiceTest {

    private final FakeOutboxRepository repository = new FakeOutboxRepository();

    @Test
    @DisplayName("发布成功后将发件箱事件标记为已投递")
    void marksSentAfterPublish() {
        repository.events.add(event());
        RecordingPublisher publisher = new RecordingPublisher(false);
        NotificationOutboxRelayService service = service(publisher);

        service.relay();

        assertThat(publisher.published).containsExactly("TICKET_ISSUED:ORD-1");
        assertThat(repository.events.getFirst().status()).isEqualTo(NotificationOutboxStatus.SENT);
        assertThat(repository.events.getFirst().attempts()).isEqualTo(1);
    }

    @Test
    @DisplayName("发布失败时保留待投递状态并记录失败原因")
    void marksRetryAfterFailure() {
        repository.events.add(event());
        RecordingPublisher publisher = new RecordingPublisher(true);
        NotificationOutboxRelayService service = service(publisher);

        service.relay();

        assertThat(publisher.published).containsExactly("TICKET_ISSUED:ORD-1");
        NotificationOutboxEvent event = repository.events.getFirst();
        assertThat(event.status()).isEqualTo(NotificationOutboxStatus.PENDING);
        assertThat(event.attempts()).isEqualTo(1);
        assertThat(event.lastError()).contains("broker down");
        assertThat(event.nextRetryAt()).isAfter(LocalDateTime.now());
    }

    @Test
    @DisplayName("抢占失败时不重复发布")
    void skipsWhenClaimLost() {
        repository.events.add(event());
        repository.claimable = false;
        RecordingPublisher publisher = new RecordingPublisher(false);
        NotificationOutboxRelayService service = service(publisher);

        service.relay();

        assertThat(publisher.published).isEmpty();
        assertThat(repository.events.getFirst().status()).isEqualTo(NotificationOutboxStatus.PENDING);
    }

    private NotificationOutboxRelayService service(NotificationEventPublisher publisher) {
        return new NotificationOutboxRelayService(repository, publisher, new SimpleMeterRegistry(),
                100, 30, 2000, 30000);
    }

    private NotificationOutboxEvent event() {
        LocalDateTime now = LocalDateTime.now().minusSeconds(1);
        return new NotificationOutboxEvent(1L, "TICKET_ISSUED:ORD-1", "TICKET_ISSUED", 7L, "ORD-1",
                "{\"eventId\":\"TICKET_ISSUED:ORD-1\"}", NotificationOutboxStatus.PENDING, 0,
                now, null, null, now, null);
    }

    private static final class RecordingPublisher implements NotificationEventPublisher {

        private final List<String> published = new ArrayList<>();

        private final boolean fail;

        private RecordingPublisher(boolean fail) {
            this.fail = fail;
        }

        @Override
        public void publish(String eventId, String messageJson) {
            published.add(eventId);
            if (fail) {
                throw new IllegalStateException("broker down");
            }
        }
    }

    private static final class FakeOutboxRepository implements NotificationOutboxRepository {

        private final List<NotificationOutboxEvent> events = new ArrayList<>();

        private boolean claimable = true;

        @Override
        public void insert(NotificationOutboxEvent event) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean existsByEventId(String eventId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<NotificationOutboxEvent> findDue(LocalDateTime now, int limit) {
            return events.stream().
                    filter(event -> event.status() == NotificationOutboxStatus.PENDING).
                    toList();
        }

        @Override
        public boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil) {
            return claimable;
        }

        @Override
        public void markSent(Long id, String token, LocalDateTime sentAt) {
            replace(id, NotificationOutboxStatus.SENT, 1, null, null, sentAt);
        }

        @Override
        public void markRetry(Long id, String token, LocalDateTime nextRetryAt, String lastError) {
            replace(id, NotificationOutboxStatus.PENDING, 1, nextRetryAt, lastError, null);
        }

        @Override
        public long countPending() {
            return 0;
        }

        @Override
        public LocalDateTime findOldestPendingCreateTime() {
            return null;
        }

        @Override
        public long countSentBefore(LocalDateTime cutoff) {
            return 0;
        }

        @Override
        public long deleteSentBefore(LocalDateTime cutoff) {
            return 0;
        }

        private void replace(Long id, NotificationOutboxStatus status, int attemptIncrement,
                             LocalDateTime nextRetryAt, String lastError, LocalDateTime sentAt) {
            for (int i = 0; i < events.size(); i++) {
                NotificationOutboxEvent event = events.get(i);
                if (event.id().equals(id)) {
                    events.set(i, new NotificationOutboxEvent(event.id(), event.eventId(), event.eventType(),
                            event.userId(), event.orderNumber(), event.messageJson(), status,
                            event.attempts() + attemptIncrement,
                            nextRetryAt == null ? event.nextRetryAt() : nextRetryAt,
                            null, lastError, event.createTime(), sentAt));
                }
            }
        }
    }
}
