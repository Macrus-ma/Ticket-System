package com.ticket.notification.application;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.domain.model.NotificationDeliveryStatus;
import com.ticket.notification.domain.model.NotificationAuditAction;
import com.ticket.notification.domain.model.NotificationAuditResult;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationDeliveryAdminServiceTest {

    private final FakeDeliveryRepository repository = new FakeDeliveryRepository();
    private final InMemoryNotificationAuditRepository auditRepository = new InMemoryNotificationAuditRepository();
    private final NotificationDeliveryAdminService service = new NotificationDeliveryAdminService(
            repository, new NotificationAuditService(auditRepository));

    @Test
    @DisplayName("失败投递分页参数越界时收敛到合法范围")
    void clampsPage() {
        service.pageFailed(0, 1000);

        assertThat(repository.page).isEqualTo(1);
        assertThat(repository.size).isEqualTo(100);
    }

    @Test
    @DisplayName("人工重试把最终失败记录交回投递仓储重置")
    void retriesFailedDelivery() {
        repository.record = delivery(NotificationDeliveryStatus.FAILED);
        repository.retryResult = true;

        service.retry(10L, 99L);

        assertThat(repository.retriedId).isEqualTo(10L);
        assertThat(repository.retriedAt).isNotNull();
        assertThat(auditRepository.audits).hasSize(1);
        assertThat(auditRepository.audits.getFirst().action())
                .isEqualTo(NotificationAuditAction.FAILED_DELIVERY_RETRY);
        assertThat(auditRepository.audits.getFirst().operatorId()).isEqualTo(99L);
        assertThat(auditRepository.audits.getFirst().beforeState()).isEqualTo("FAILED");
        assertThat(auditRepository.audits.getFirst().afterState()).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("非最终失败记录和并发状态变化都拒绝重试")
    void rejectsNonFailedOrRace() {
        repository.record = delivery(NotificationDeliveryStatus.SENT);
        assertThatThrownBy(() -> service.retry(10L, 99L)).isInstanceOf(BusinessException.class);
        assertThat(repository.retriedId).isNull();

        repository.record = delivery(NotificationDeliveryStatus.FAILED);
        repository.retryResult = false;
        assertThatThrownBy(() -> service.retry(10L, 99L)).isInstanceOf(BusinessException.class);
        assertThat(auditRepository.audits).extracting(record -> record.result())
                .containsExactly(NotificationAuditResult.REJECTED, NotificationAuditResult.REJECTED);
    }

    private NotificationDelivery delivery(NotificationDeliveryStatus status) {
        LocalDateTime now = LocalDateTime.now();
        return new NotificationDelivery(10L, 20L, "TICKET_ISSUED:ORD-1", 7L, DeliveryChannel.EMAIL,
                "user7@mock.tickets.local", "出票成功", "正文", status, 5, now, "boom", null, now);
    }

    private static final class FakeDeliveryRepository implements NotificationDeliveryRepository {

        private NotificationDelivery record;
        private boolean retryResult;
        private Long retriedId;
        private LocalDateTime retriedAt;
        private int page;
        private int size;

        @Override
        public void insert(NotificationDelivery delivery) {
            throw new UnsupportedOperationException();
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
            this.page = page;
            this.size = size;
            return PageResult.empty(page, size);
        }

        @Override
        public Optional<NotificationDelivery> findById(Long id) {
            return record != null && record.id().equals(id) ? Optional.of(record) : Optional.empty();
        }

        @Override
        public boolean retryFailed(Long id, LocalDateTime now) {
            retriedId = id;
            retriedAt = now;
            return retryResult;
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
