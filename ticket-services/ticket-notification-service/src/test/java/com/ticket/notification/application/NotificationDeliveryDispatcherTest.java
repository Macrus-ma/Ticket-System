package com.ticket.notification.application;

import com.ticket.common.core.api.PageResult;
import com.ticket.api.user.dto.UserContactDTO;
import com.ticket.notification.application.port.UserContactProvider;
import com.ticket.notification.application.support.NotificationChannelRegistry;
import com.ticket.notification.application.support.NotificationChannelResilienceSettings;
import com.ticket.notification.application.support.NotificationChannelSender;
import com.ticket.notification.application.support.NotificationDeliverySettings;
import com.ticket.notification.application.support.NotificationMetrics;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.channel.NotificationChannel;
import com.ticket.notification.domain.channel.NotificationChannelMessage;
import com.ticket.notification.domain.channel.NotificationPermanentChannelException;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.domain.model.NotificationDeliveryStatus;
import com.ticket.notification.domain.model.NotificationPreference;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import com.ticket.notification.domain.repository.NotificationPreferenceRepository;
import com.ticket.notification.infrastructure.config.NotificationChannelProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationDeliveryDispatcherTest {

    private final FakeDeliveryRepository repository = new FakeDeliveryRepository();
    private final FakePreferenceRepository preferences = new FakePreferenceRepository();
    private final List<AutoCloseable> closeables = new ArrayList<>();

    @AfterEach
    void closeResources() throws Exception {
        for (int i = closeables.size() - 1; i >= 0; i--) {
            closeables.get(i).close();
        }
    }

    @Test
    @DisplayName("渠道发送成功后标记已投递并累计尝试次数")
    void marksSentAfterChannelAccepts() {
        repository.events.add(delivery(1L));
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
        repository.events.add(delivery(1L));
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
        repository.events.add(delivery(1L));
        RecordingChannel channel = new RecordingChannel(true);
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 1);

        dispatcher.dispatch();

        assertThat(repository.events.getFirst().status()).isEqualTo(NotificationDeliveryStatus.FAILED);
        assertThat(repository.events.getFirst().attempts()).isEqualTo(1);
    }

    @Test
    @DisplayName("抢占失败时不重复发送")
    void skipsWhenClaimLost() {
        repository.events.add(delivery(1L));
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
        repository.events.add(delivery(1L));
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

    @Test
    @DisplayName("配置并发度后多个投递任务可以同时发送")
    void sendsConcurrently() throws Exception {
        repository.events.add(delivery(1L));
        repository.events.add(delivery(2L));
        BlockingChannel channel = new BlockingChannel(2);
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 3, 2);

        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            Future<?> result = caller.submit(dispatcher::dispatch);
            assertThat(channel.awaitStarted()).isTrue();
            assertThat(channel.maxActive.get()).isEqualTo(2);
            channel.release();
            result.get(5, TimeUnit.SECONDS);
        } finally {
            caller.shutdownNow();
        }

        assertThat(channel.sent.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("渠道熔断打开时保留待投递且不消耗最大尝试次数")
    void keepsPendingWhenCircuitOpen() {
        repository.events.add(delivery(1L));
        repository.events.add(delivery(2L));
        repository.events.add(delivery(3L));
        RecordingChannel channel = new RecordingChannel(true);
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 5, 1,
                new NotificationChannelResilienceSettings(Duration.ofSeconds(5), 50f, 2, 2,
                        Duration.ofSeconds(1), 1));

        dispatcher.dispatch();

        assertThat(channel.sent).hasSize(2);
        NotificationDelivery openDelivery = repository.events.stream()
                .filter(delivery -> delivery.id().equals(3L)).findFirst().orElseThrow();
        assertThat(openDelivery.status()).isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(openDelivery.attempts()).isZero();
        assertThat(openDelivery.lastError()).contains("熔断中");
        assertThat(openDelivery.nextRetryAt()).isAfter(LocalDateTime.now());
    }

    @Test
    @DisplayName("SMTP 投递前解析真实邮箱并更新收件人快照")
    void resolvesSmtpRecipientAtDispatch() {
        repository.events.add(delivery(1L));
        RecordingChannel channel = new RecordingChannel(false);
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 3, 1, defaultResilience(),
                smtpResolver(userId -> new UserContactDTO(userId, "real@example.test", null)));

        dispatcher.dispatch();

        assertThat(channel.sent).hasSize(1);
        assertThat(channel.sent.getFirst().recipient()).isEqualTo("real@example.test");
        assertThat(repository.updatedRecipients).containsExactly("real@example.test");
        assertThat(repository.events.getFirst().status()).isEqualTo(NotificationDeliveryStatus.SENT);
    }

    @Test
    @DisplayName("SMTP 用户未绑定邮箱时永久失败且不调用渠道")
    void missingEmailFailsPermanently() {
        repository.events.add(delivery(1L));
        RecordingChannel channel = new RecordingChannel(false);
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 3, 1, defaultResilience(),
                smtpResolver(userId -> new UserContactDTO(userId, " ", null)));

        dispatcher.dispatch();

        assertThat(channel.sent).isEmpty();
        NotificationDelivery delivery = repository.events.getFirst();
        assertThat(delivery.status()).isEqualTo(NotificationDeliveryStatus.FAILED);
        assertThat(delivery.attempts()).isEqualTo(1);
        assertThat(delivery.lastError()).contains("未绑定邮箱");
    }

    @Test
    @DisplayName("永久失败不按最大尝试次数重试，直接进入最终失败")
    void permanentFailureSkipsRetry() {
        repository.events.add(delivery(1L));
        PermanentChannel channel = new PermanentChannel();
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 3);

        dispatcher.dispatch();

        assertThat(channel.invocations).isEqualTo(1);
        NotificationDelivery delivery = repository.events.getFirst();
        assertThat(delivery.status()).isEqualTo(NotificationDeliveryStatus.FAILED);
        assertThat(delivery.attempts()).isEqualTo(1);
        assertThat(delivery.lastError()).contains("invalid address");
    }

    private NotificationDeliveryDispatcher dispatcher(NotificationChannel channel, int maxAttempts) {
        return dispatcher(channel, maxAttempts, 1, defaultResilience());
    }

    private NotificationDeliveryDispatcher dispatcher(NotificationChannel channel, int maxAttempts, int concurrency) {
        return dispatcher(channel, maxAttempts, concurrency, defaultResilience());
    }

    private NotificationDeliveryDispatcher dispatcher(NotificationChannel channel, int maxAttempts, int concurrency,
                                                      NotificationChannelResilienceSettings resilienceSettings) {
        return dispatcher(channel, maxAttempts, concurrency, resilienceSettings,
                new NotificationRecipientResolver(new NotificationChannelProperties(), userId -> null));
    }

    private NotificationDeliveryDispatcher dispatcher(NotificationChannel channel, int maxAttempts, int concurrency,
                                                      NotificationChannelResilienceSettings resilienceSettings,
                                                      NotificationRecipientResolver resolver) {
        NotificationChannelSender sender = new NotificationChannelSender(resilienceSettings);
        closeables.add(sender);
        NotificationDeliveryDispatcher dispatcher = new NotificationDeliveryDispatcher(
                repository,
                new NotificationChannelRegistry(List.of(channel)),
                new NotificationMetrics(new SimpleMeterRegistry()),
                new NotificationPreferenceService(preferences,
                        new NotificationAuditService(new InMemoryNotificationAuditRepository())),
                new NotificationDeliverySettings(100, 30, maxAttempts, 2000, 30000, concurrency),
                sender,
                resolver);
        closeables.add(dispatcher);
        return dispatcher;
    }

    private NotificationChannelResilienceSettings defaultResilience() {
        return new NotificationChannelResilienceSettings(
                Duration.ofSeconds(5), 50f, 20, 10, Duration.ofSeconds(10), 2);
    }

    private NotificationRecipientResolver smtpResolver(UserContactProvider contacts) {
        NotificationChannelProperties properties = new NotificationChannelProperties();
        properties.getEmail().setProvider(NotificationChannelProperties.Email.Provider.SMTP);
        return new NotificationRecipientResolver(properties, contacts);
    }

    private NotificationDelivery delivery(long id) {
        LocalDateTime now = LocalDateTime.now().minusSeconds(1);
        return new NotificationDelivery(id, 100L, "TICKET_ISSUED:ORD-" + id, 7L, DeliveryChannel.EMAIL,
                "user7@mock.tickets.local", "出票成功", "订单 ORD-7 已出票",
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

    private static final class PermanentChannel implements NotificationChannel {

        private int invocations;

        @Override
        public DeliveryChannel channel() {
            return DeliveryChannel.EMAIL;
        }

        @Override
        public void send(NotificationChannelMessage message) {
            invocations++;
            throw new NotificationPermanentChannelException("invalid address");
        }
    }

    private static final class BlockingChannel implements NotificationChannel {

        private final CountDownLatch started;

        private final CountDownLatch release = new CountDownLatch(1);

        private final AtomicInteger active = new AtomicInteger();

        private final AtomicInteger maxActive = new AtomicInteger();

        private final AtomicInteger sent = new AtomicInteger();

        private BlockingChannel(int expectedConcurrency) {
            this.started = new CountDownLatch(expectedConcurrency);
        }

        @Override
        public DeliveryChannel channel() {
            return DeliveryChannel.EMAIL;
        }

        @Override
        public void send(NotificationChannelMessage message) {
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            started.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("等待并发发送释放超时");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("并发发送被中断", e);
            } finally {
                active.decrementAndGet();
            }
            sent.incrementAndGet();
        }

        private boolean awaitStarted() throws InterruptedException {
            return started.await(5, TimeUnit.SECONDS);
        }

        private void release() {
            release.countDown();
        }
    }

    private static final class FakeDeliveryRepository implements NotificationDeliveryRepository {

        private final List<NotificationDelivery> events = new ArrayList<>();

        private final List<String> updatedRecipients = new ArrayList<>();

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
        public boolean updateRecipient(Long id, String token, String recipient) {
            updatedRecipients.add(recipient);
            return true;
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
