package com.ticket.notification.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.api.notification.event.NotificationEventType;
import com.ticket.api.notification.event.TicketAutoRefundedPayload;
import com.ticket.api.notification.event.TicketAutoRefundFailedPayload;
import com.ticket.api.notification.event.TicketChangedPayload;
import com.ticket.api.notification.event.TicketIssuedPayload;
import com.ticket.api.notification.event.TicketRefundedPayload;
import com.ticket.common.core.api.PageResult;
import com.ticket.notification.application.support.NotificationMetrics;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.model.Notification;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.domain.model.NotificationDeliveryStatus;
import com.ticket.notification.domain.model.NotificationPreference;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import com.ticket.notification.domain.repository.NotificationPreferenceRepository;
import com.ticket.notification.domain.repository.NotificationRepository;
import com.ticket.notification.infrastructure.config.NotificationChannelProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationConsumeServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final FakeNotificationRepository repository = new FakeNotificationRepository();
    private final FakeNotificationDeliveryRepository deliveryRepository = new FakeNotificationDeliveryRepository();
    private final NotificationDeliveryService deliveryService = new NotificationDeliveryService(
            deliveryRepository,
            new NotificationChannelRouter(new NotificationChannelProperties()),
            new NotificationRecipientResolver(new NotificationChannelProperties(), userId -> null),
            new NotificationPreferenceService(new EmptyPreferenceRepository(),
                    new NotificationAuditService(new InMemoryNotificationAuditRepository())));
    private final List<Object> publishedEvents = new ArrayList<>();
    private final NotificationConsumeService service = new NotificationConsumeService(
            repository, new NotificationMessageRenderer(), deliveryService, objectMapper, publishedEvents::add,
            new NotificationMetrics(new SimpleMeterRegistry()));

    @Test
    @DisplayName("消费出票成功事件生成一条站内信")
    void createsNotification() throws JsonProcessingException {
        service.consume(ticketIssuedEvent("TICKET_ISSUED:ORD-1"));

        assertThat(repository.inserted).hasSize(1);
        Notification notification = repository.inserted.getFirst();
        assertThat(notification.eventId()).isEqualTo("TICKET_ISSUED:ORD-1");
        assertThat(notification.type()).isEqualTo(NotificationEventType.TICKET_ISSUED);
        assertThat(notification.title()).isEqualTo("出票成功");
        assertThat(notification.content()).contains("ORD-1", "周末音乐会");
        assertThat(notification.readAt()).isNull();
        assertThat(notification.id()).isNotNull();
        assertThat(deliveryRepository.inserted).hasSize(2);
        assertThat(deliveryRepository.inserted).extracting(NotificationDelivery::channel)
                .containsExactlyInAnyOrder(DeliveryChannel.EMAIL, DeliveryChannel.SMS);
        assertThat(deliveryRepository.inserted).allMatch(delivery ->
                delivery.notificationId().equals(notification.id())
                        && delivery.status() == NotificationDeliveryStatus.PENDING
                        && delivery.status().code() == 0);
        assertThat(publishedEvents).hasSize(1);
    }

    @Test
    @DisplayName("同一个 eventId 重复投递只生成一条站内信")
    void duplicateEventIsIdempotent() throws JsonProcessingException {
        NotificationEvent event = ticketIssuedEvent("TICKET_ISSUED:ORD-1");
        service.consume(event);
        service.consume(event);

        assertThat(repository.inserted).hasSize(1);
        assertThat(deliveryRepository.inserted).hasSize(2);
        assertThat(publishedEvents).hasSize(1);
    }

    @Test
    @DisplayName("并发重复投递撞唯一索引时按幂等成功处理")
    void duplicateKeyIsIdempotent() throws JsonProcessingException {
        repository.failOnInsert = true;

        service.consume(ticketIssuedEvent("TICKET_ISSUED:ORD-1"));

        assertThat(repository.inserted).isEmpty();
        assertThat(deliveryRepository.inserted).isEmpty();
        assertThat(publishedEvents).isEmpty();
    }

    @Test
    @DisplayName("消费退票成功事件生成退款通知")
    void createsRefundNotification() throws JsonProcessingException {
        TicketRefundedPayload payload = new TicketRefundedPayload(
                "TR-1", "TICKETCODE000001", "周末音乐会",
                LocalDateTime.of(2026, 12, 20, 19, 30), "VIP",
                new BigDecimal("200.00"), new BigDecimal("20.00"), new BigDecimal("180.00"),
                "用户申请退票", LocalDateTime.of(2026, 12, 19, 19, 0));
        NotificationEvent event = new NotificationEvent("TICKET_REFUNDED:TR-1",
                NotificationEventType.TICKET_REFUNDED, 7L, "ORD-2",
                LocalDateTime.of(2026, 12, 19, 19, 0), objectMapper.valueToTree(payload));

        service.consume(event);

        Notification notification = repository.inserted.getFirst();
        assertThat(notification.type()).isEqualTo(NotificationEventType.TICKET_REFUNDED);
        assertThat(notification.title()).isEqualTo("退款成功");
        assertThat(notification.bizNo()).isEqualTo("TR-1");
        assertThat(notification.content()).contains("ORD-2", "180");
        assertThat(deliveryRepository.inserted).hasSize(2);
    }

    @Test
    @DisplayName("消费改签成功事件生成改签通知")
    void createsChangeNotification() throws JsonProcessingException {
        TicketChangedPayload payload = new TicketChangedPayload(
                "CHG-1", "TICKETCODE000002", "周末音乐会", "大剧院",
                LocalDateTime.of(2026, 12, 20, 19, 30), LocalDateTime.of(2026, 12, 21, 19, 30),
                "VIP", "VIP", "A-01", "B-02", LocalDateTime.of(2026, 12, 19, 19, 30));
        NotificationEvent event = new NotificationEvent("TICKET_CHANGED:CHG-1",
                NotificationEventType.TICKET_CHANGED, 7L, "ORD-3",
                LocalDateTime.of(2026, 12, 19, 19, 30), objectMapper.valueToTree(payload));

        service.consume(event);

        Notification notification = repository.inserted.getFirst();
        assertThat(notification.type()).isEqualTo(NotificationEventType.TICKET_CHANGED);
        assertThat(notification.title()).isEqualTo("改签成功");
        assertThat(notification.bizNo()).isEqualTo("CHG-1");
        assertThat(notification.content()).contains("A-01", "B-02");
        assertThat(deliveryRepository.inserted).hasSize(2);
    }

    @Test
    @DisplayName("消费自动退款成功事件生成订单级通知")
    void createsAutoRefundedNotification() throws JsonProcessingException {
        TicketAutoRefundedPayload payload = new TicketAutoRefundedPayload(
                "AUTO-ORD-4", new BigDecimal("200.00"), "出票超时自动退款",
                LocalDateTime.of(2026, 12, 19, 20, 0));
        NotificationEvent event = new NotificationEvent("TICKET_AUTO_REFUNDED:AUTO-ORD-4",
                NotificationEventType.TICKET_AUTO_REFUNDED, 7L, "ORD-4",
                LocalDateTime.of(2026, 12, 19, 20, 0), objectMapper.valueToTree(payload));

        service.consume(event);

        Notification notification = repository.inserted.getFirst();
        assertThat(notification.type()).isEqualTo(NotificationEventType.TICKET_AUTO_REFUNDED);
        assertThat(notification.title()).isEqualTo("自动退款成功");
        assertThat(notification.bizNo()).isEqualTo("AUTO-ORD-4");
        assertThat(notification.content()).contains("ORD-4", "200 元", "原路退回");
        assertThat(deliveryRepository.inserted).hasSize(2);
    }

    @Test
    @DisplayName("消费自动退款最终失败事件生成需人工处理的通知")
    void createsAutoRefundFailedNotification() throws JsonProcessingException {
        TicketAutoRefundFailedPayload payload = new TicketAutoRefundFailedPayload(
                "AUTO-ORD-5", new BigDecimal("200.00"), "出票超时自动退款",
                "支付服务退款失败", LocalDateTime.of(2026, 12, 19, 20, 0));
        NotificationEvent event = new NotificationEvent("TICKET_AUTO_REFUND_FAILED:AUTO-ORD-5",
                NotificationEventType.TICKET_AUTO_REFUND_FAILED, 7L, "ORD-5",
                LocalDateTime.of(2026, 12, 19, 20, 0), objectMapper.valueToTree(payload));

        service.consume(event);

        Notification notification = repository.inserted.getFirst();
        assertThat(notification.type()).isEqualTo(NotificationEventType.TICKET_AUTO_REFUND_FAILED);
        assertThat(notification.title()).isEqualTo("自动退款失败");
        assertThat(notification.bizNo()).isEqualTo("AUTO-ORD-5");
        assertThat(notification.content()).contains("ORD-5", "支付服务退款失败", "联系客服");
        assertThat(deliveryRepository.inserted).hasSize(2);
    }

    private NotificationEvent ticketIssuedEvent(String eventId) throws JsonProcessingException {
        TicketIssuedPayload payload = new TicketIssuedPayload(
                1001L,
                "周末音乐会",
                "大剧院",
                LocalDateTime.of(2026, 12, 20, 19, 30),
                "VIP",
                1,
                new BigDecimal("100.00"),
                LocalDateTime.of(2026, 12, 19, 18, 0));
        JsonNode node = objectMapper.valueToTree(payload);
        return new NotificationEvent(eventId, NotificationEventType.TICKET_ISSUED, 7L,
                "ORD-1", LocalDateTime.of(2026, 12, 19, 18, 0), node);
    }

    private static final class FakeNotificationRepository implements NotificationRepository {

        private final List<Notification> inserted = new ArrayList<>();

        private boolean failOnInsert;

        @Override
        public void insert(Notification notification) {
            if (failOnInsert) {
                throw new DuplicateKeyException("duplicate eventId");
            }
            inserted.add(notification);
        }

        @Override
        public boolean existsByEventId(String eventId) {
            return inserted.stream().anyMatch(notification -> notification.eventId().equals(eventId));
        }

        @Override
        public PageResult<Notification> pageByUser(Long userId, int page, int size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public long countUnread(Long userId) {
            throw new UnsupportedOperationException();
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

    private static final class FakeNotificationDeliveryRepository implements NotificationDeliveryRepository {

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

    private static final class EmptyPreferenceRepository implements NotificationPreferenceRepository {

        @Override
        public Optional<NotificationPreference> findByUserId(Long userId) {
            return Optional.empty();
        }

        @Override
        public void upsert(NotificationPreference preference) {
            throw new UnsupportedOperationException();
        }
    }
}
