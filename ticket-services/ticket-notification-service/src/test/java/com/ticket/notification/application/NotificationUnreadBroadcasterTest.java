package com.ticket.notification.application;

import com.ticket.common.core.api.PageResult;
import com.ticket.notification.application.port.NotificationUnreadPublisher;
import com.ticket.notification.domain.model.Notification;
import com.ticket.notification.domain.repository.NotificationRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationUnreadBroadcasterTest {

    private final RecordingRegistry registry = new RecordingRegistry();
    private final RecordingPublisher publisher = new RecordingPublisher();
    private final NotificationUnreadBroadcaster broadcaster =
            new NotificationUnreadBroadcaster(new FakeNotificationRepository(), registry, publisher);

    @Test
    @DisplayName("未读数变化后先推本实例连接，再向其他实例广播")
    void sendsLocalThenRemote() {
        broadcaster.onUnreadChanged(new NotificationUnreadChangedEvent(7L));

        assertThat(registry.sent).containsExactly(5L);
        assertThat(publisher.published).containsExactly("7:5");
    }

    @Test
    @DisplayName("广播下游异常不影响调用方")
    void ignoresBroadcastFailure() {
        registry.fail = true;

        broadcaster.onUnreadChanged(new NotificationUnreadChangedEvent(7L));

        assertThat(publisher.published).isEmpty();
    }

    private static final class RecordingRegistry extends NotificationSseRegistry {

        private final List<Long> sent = new ArrayList<>();
        private boolean fail;

        @Override
        public void sendToUser(Long userId, long unreadCount) {
            if (fail) {
                throw new IllegalStateException("sse down");
            }
            sent.add(unreadCount);
        }
    }

    private static final class RecordingPublisher implements NotificationUnreadPublisher {

        private final List<String> published = new ArrayList<>();

        @Override
        public void publish(Long userId, long unreadCount) {
            published.add(userId + ":" + unreadCount);
        }
    }

    private static final class FakeNotificationRepository implements NotificationRepository {

        @Override
        public void insert(Notification notification) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean existsByEventId(String eventId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PageResult<Notification> pageByUser(Long userId, int page, int size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public long countUnread(Long userId) {
            return 5;
        }

        @Override
        public Optional<Notification> findById(Long id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int markRead(Long id, Long userId, LocalDateTime readAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int markAllRead(Long userId, LocalDateTime readAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public long countReadBefore(LocalDateTime cutoff) {
            return 0;
        }

        @Override
        public long deleteReadBefore(LocalDateTime cutoff) {
            return 0;
        }
    }
}
