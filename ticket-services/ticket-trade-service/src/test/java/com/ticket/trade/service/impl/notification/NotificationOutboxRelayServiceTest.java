package com.ticket.trade.service.impl.notification;

import com.ticket.trade.entity.notification.NotificationOutboxEvent;
import com.ticket.trade.enums.notification.NotificationOutboxStatus;
import com.ticket.trade.port.notification.NotificationEventPublisher;
import com.ticket.trade.repository.notification.NotificationOutboxRepository;
import com.ticket.trade.service.impl.ticket.TestRepositorySupport;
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
        assertThat(repository.events.getFirst().getStatus()).isEqualTo(NotificationOutboxStatus.SENT);
        assertThat(repository.events.getFirst().getAttempts()).isEqualTo(1);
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
        assertThat(event.getStatus()).isEqualTo(NotificationOutboxStatus.PENDING);
        assertThat(event.getAttempts()).isEqualTo(1);
        assertThat(event.getLastError()).contains("broker down");
        assertThat(event.getNextRetryAt()).isAfter(LocalDateTime.now());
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
        assertThat(repository.events.getFirst().getStatus()).isEqualTo(NotificationOutboxStatus.PENDING);
    }

    @Test
    void stalePublisherCannotAcknowledgeAnotherLease() {
        var metrics = new SimpleMeterRegistry();
        repository.events.add(event());
        NotificationEventPublisher delayed = (id, body) -> repository.owner = "next-worker";
        new NotificationOutboxRelayService(repository, delayed, metrics, 100, 30, 2000, 30000).relay();

        assertThat(repository.events.getFirst().getStatus()).isEqualTo(NotificationOutboxStatus.PENDING);
        assertThat(metrics.get("ticket.trade.notification.outbox.publish").
                tag("outcome", "claim_lost").counter().count()).isEqualTo(1);
    }

    private NotificationOutboxRelayService service(NotificationEventPublisher publisher) {
        return new NotificationOutboxRelayService(repository, publisher, new SimpleMeterRegistry(),
                100, 30, 2000, 30000);
    }

    private NotificationOutboxEvent event() {
        LocalDateTime now = LocalDateTime.now().minusSeconds(1);
        return NotificationOutboxEvent.builder().
                id(1L).
                eventId("TICKET_ISSUED:ORD-1").
                eventType("TICKET_ISSUED").
                userId(7L).
                orderNumber("ORD-1").
                messageJson("{\"eventId\":\"TICKET_ISSUED:ORD-1\"}").
                status(NotificationOutboxStatus.PENDING).
                attempts(0).
                nextRetryAt(now).
                createTime(now).
                build();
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

    private static final class FakeOutboxRepository extends TestRepositorySupport<NotificationOutboxEvent>
            implements NotificationOutboxRepository {

        private final List<NotificationOutboxEvent> events = new ArrayList<>();

        private boolean claimable = true;
        private String owner;

        @Override
        public boolean save(NotificationOutboxEvent event) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean existsByEventId(String eventId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<NotificationOutboxEvent> findDue(LocalDateTime now, int limit) {
            return events.stream().
                    filter(event -> event.getStatus() == NotificationOutboxStatus.PENDING).
                    toList();
        }

        @Override
        public boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil) {
            owner = token;
            return claimable;
        }

        @Override
        public boolean markSent(Long id, String token, LocalDateTime sentAt) {
            if (!token.equals(owner)) {
                return false;
            }
            replace(id, NotificationOutboxStatus.SENT, 1, null, null, sentAt);
            return true;
        }

        @Override
        public boolean markRetry(Long id, String token, LocalDateTime nextRetryAt, String lastError) {
            if (!token.equals(owner)) {
                return false;
            }
            replace(id, NotificationOutboxStatus.PENDING, 1, nextRetryAt, lastError, null);
            return true;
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
                if (event.getId().equals(id)) {
                    events.set(i, event.toBuilder().
                            status(status).
                            attempts(event.getAttempts() + attemptIncrement).
                            nextRetryAt(nextRetryAt == null ? event.getNextRetryAt() : nextRetryAt).
                            claimToken(null).
                            lastError(lastError).
                            sentAt(sentAt).
                            build());
                }
            }
        }
    }
}
