package com.ticket.notification.service.impl;

import com.ticket.api.user.dto.UserContactDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.notification.channel.DeliveryChannel;
import com.ticket.notification.channel.NotificationChannel;
import com.ticket.notification.channel.NotificationChannelMessage;
import com.ticket.notification.channel.NotificationPermanentChannelException;
import com.ticket.notification.config.NotificationChannelProperties;
import com.ticket.notification.entity.NotificationDelivery;
import com.ticket.notification.entity.NotificationPreference;
import com.ticket.notification.enums.NotificationDeliveryStatus;
import com.ticket.notification.port.UserContactProvider;
import com.ticket.notification.repository.NotificationDeliveryRepository;
import com.ticket.notification.repository.NotificationPreferenceRepository;
import com.ticket.notification.support.NotificationChannelRegistry;
import com.ticket.notification.support.NotificationChannelResilienceSettings;
import com.ticket.notification.support.NotificationChannelSender;
import com.ticket.notification.support.NotificationDeliverySettings;
import com.ticket.notification.support.NotificationMetrics;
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
        assertThat(delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
        assertThat(delivery.getAttempts()).isEqualTo(1);
        assertThat(delivery.getSentAt()).isNotNull();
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
        assertThat(delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(delivery.getAttempts()).isEqualTo(1);
        assertThat(delivery.getLastError()).contains("channel down");
        assertThat(delivery.getNextRetryAt()).isAfter(LocalDateTime.now());
    }

    @Test
    @DisplayName("达到最大尝试次数后进入最终失败")
    void failsAfterMaxAttempts() {
        repository.events.add(delivery(1L));
        RecordingChannel channel = new RecordingChannel(true);
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 1);

        dispatcher.dispatch();

        assertThat(repository.events.getFirst().getStatus()).isEqualTo(NotificationDeliveryStatus.FAILED);
        assertThat(repository.events.getFirst().getAttempts()).isEqualTo(1);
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
        assertThat(repository.events.getFirst().getStatus()).isEqualTo(NotificationDeliveryStatus.PENDING);
    }

    @Test
    @DisplayName("发送前发现用户关闭渠道时取消任务且不调用渠道")
    void cancelsWhenPreferenceDisabled() {
        repository.events.add(delivery(1L));
        preferences.preference = NotificationPreference.builder().
                id(1L).
                userId(7L).
                emailEnabled(false).
                smsEnabled(true).
                createTime(LocalDateTime.now()).
                updateTime(LocalDateTime.now()).
                build();
        RecordingChannel channel = new RecordingChannel(false);
        NotificationDeliveryDispatcher dispatcher = dispatcher(channel, 3);

        dispatcher.dispatch();

        assertThat(channel.sent).isEmpty();
        NotificationDelivery delivery = repository.events.getFirst();
        assertThat(delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.CANCELLED);
        assertThat(delivery.getAttempts()).isZero();
        assertThat(delivery.getLastError()).contains("用户已关闭渠道");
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
        NotificationDelivery openDelivery = repository.events.stream().
                filter(delivery -> delivery.getId().equals(3L)).findFirst().orElseThrow();
        assertThat(openDelivery.getStatus()).isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(openDelivery.getAttempts()).isZero();
        assertThat(openDelivery.getLastError()).contains("熔断中");
        assertThat(openDelivery.getNextRetryAt()).isAfter(LocalDateTime.now());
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
        assertThat(repository.events.getFirst().getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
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
        assertThat(delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.FAILED);
        assertThat(delivery.getAttempts()).isEqualTo(1);
        assertThat(delivery.getLastError()).contains("未绑定邮箱");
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
        assertThat(delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.FAILED);
        assertThat(delivery.getAttempts()).isEqualTo(1);
        assertThat(delivery.getLastError()).contains("invalid address");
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
                new NotificationPreferenceServiceImpl(preferences,
                        new NotificationAuditServiceImpl(new InMemoryNotificationAuditRepository())),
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
        return NotificationDelivery.builder().
                id(id).
                notificationId(100L).
                eventId("TICKET_ISSUED:ORD-" + id).
                userId(7L).
                channel(DeliveryChannel.EMAIL).
                recipient("user7@mock.tickets.local").
                title("出票成功").
                content("订单 ORD-7 已出票").
                status(NotificationDeliveryStatus.PENDING).
                attempts(0).
                nextRetryAt(now).
                createTime(now).
                build();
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

    private static final class FakeDeliveryRepository extends NotificationTestRepositorySupport<NotificationDelivery>
            implements NotificationDeliveryRepository {

        private final List<NotificationDelivery> events = new ArrayList<>();

        private final List<String> updatedRecipients = new ArrayList<>();

        private boolean claimable = true;

        @Override
        public List<NotificationDelivery> findDue(LocalDateTime now, int limit) {
            return events.stream().filter(delivery ->
                    delivery.getStatus() == NotificationDeliveryStatus.PENDING).toList();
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
                if (delivery.getId().equals(id)) {
                    events.set(i, delivery.toBuilder().
                            status(NotificationDeliveryStatus.CANCELLED).
                            lastError(reason).
                            build());
                }
            }
        }

        @Override
        public PageResult<NotificationDelivery> pageFailed(int page, int size) {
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
                if (delivery.getId().equals(id)) {
                    events.set(i, delivery.toBuilder().
                            status(status).
                            attempts(attempts).
                            nextRetryAt(nextRetryAt == null ? delivery.getNextRetryAt() : nextRetryAt).
                            lastError(lastError).
                            sentAt(sentAt).
                            build());
                }
            }
        }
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
            throw new UnsupportedOperationException();
        }
    }
}
