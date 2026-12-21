package com.ticket.notification.service.impl;

import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.api.notification.event.NotificationEventType;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.notification.entity.NotificationAudit;
import com.ticket.notification.entity.NotificationDeadLetter;
import com.ticket.notification.enums.NotificationAuditAction;
import com.ticket.notification.enums.NotificationAuditResult;
import com.ticket.notification.enums.NotificationDeadLetterStatus;
import com.ticket.notification.port.NotificationReplayPublisher;
import com.ticket.notification.repository.NotificationDeadLetterRepository;
import com.ticket.notification.service.NotificationDeadLetterService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationDeadLetterServiceTest {

    private final FakeDeadLetterRepository repository = new FakeDeadLetterRepository();
    private final FakeReplayPublisher publisher = new FakeReplayPublisher();
    private final InMemoryNotificationAuditRepository auditRepository = new InMemoryNotificationAuditRepository();
    private final NotificationDeadLetterService service = new NotificationDeadLetterServiceImpl(
            repository, publisher, new NotificationAuditServiceImpl(auditRepository));

    @Test
    @DisplayName("消费重试耗尽后按事件信息保存死信并截断错误")
    void recordsEventFailure() {
        service.record(new NotificationEvent("TICKET_ISSUED:ORD-1", NotificationEventType.TICKET_ISSUED,
                        7L, "ORD-1", LocalDateTime.now(), null),
                "{\"eventId\":\"TICKET_ISSUED:ORD-1\"}", "boom".repeat(200), 3);

        NotificationDeadLetter record = repository.upserted.getFirst();
        assertThat(record.getEventId()).isEqualTo("TICKET_ISSUED:ORD-1");
        assertThat(record.getEventType()).isEqualTo("TICKET_ISSUED");
        assertThat(record.getErrorMessage()).hasSize(500);
        assertThat(record.getAttempts()).isEqualTo(3);
        assertThat(record.getStatus()).isEqualTo(NotificationDeadLetterStatus.PENDING);
    }

    @Test
    @DisplayName("无法解析的消息没有事件字段，仍保存原始消息供排查")
    void recordsUnparseableMessage() {
        service.recordUnparseable("{bad-json", "invalid", 1);

        NotificationDeadLetter record = repository.upserted.getFirst();
        assertThat(record.getEventId()).isNull();
        assertThat(record.getEventType()).isNull();
        assertThat(record.getMessageJson()).isEqualTo("{bad-json");
        assertThat(record.getAttempts()).isEqualTo(1);
    }

    @Test
    @DisplayName("重放死信重新发布原始消息，并按尝试次数条件标记已重放")
    void replaysMessage() {
        repository.records.add(deadLetter(1L, "TICKET_ISSUED:ORD-1", NotificationDeadLetterStatus.PENDING));
        repository.markResult = 1;

        service.replay(1L, 99L);

        assertThat(publisher.published).containsExactly("TICKET_ISSUED:ORD-1");
        assertThat(publisher.lastMessageJson).contains("原始消息");
        assertThat(repository.markedExpectedAttempts).isEqualTo(0);
        assertThat(auditRepository.audits).hasSize(1);
        assertThat(auditRepository.audits.getFirst().getAction()).
                isEqualTo(NotificationAuditAction.DEAD_LETTER_REPLAY);
        assertThat(auditRepository.audits.getFirst().getOperatorId()).isEqualTo(99L);
        assertThat(auditRepository.audits.getFirst().getResult()).isEqualTo(NotificationAuditResult.SUCCESS);
        assertThat(auditRepository.audits.getFirst().getBeforeState()).isEqualTo("PENDING");
        assertThat(auditRepository.audits.getFirst().getAfterState()).isEqualTo("REPLAYED");
    }

    @Test
    @DisplayName("已重放或 PUBLISH 失败时不会误标状态")
    void replayFailures() {
        repository.records.add(deadLetter(1L, "TICKET_ISSUED:ORD-1", NotificationDeadLetterStatus.REPLAYED));
        assertThatThrownBy(() -> service.replay(1L, 99L)).isInstanceOf(BusinessException.class);

        repository.records.clear();
        repository.records.add(deadLetter(2L, "TICKET_ISSUED:ORD-2", NotificationDeadLetterStatus.PENDING));
        publisher.fail = true;
        assertThatThrownBy(() -> service.replay(2L, 99L)).isInstanceOf(IllegalStateException.class);
        assertThat(repository.markReplayedCount).isZero();
        assertThat(auditRepository.audits).extracting(NotificationAudit::getResult).
                containsExactly(NotificationAuditResult.REJECTED, NotificationAuditResult.FAILED);
    }

    @Test
    @DisplayName("分页参数越界时收敛到合法范围")
    void clampsPage() {
        service.page(0, 1000);

        assertThat(repository.page).isEqualTo(1);
        assertThat(repository.size).isEqualTo(100);
    }

    private NotificationDeadLetter deadLetter(Long id, String eventId, NotificationDeadLetterStatus status) {
        LocalDateTime now = LocalDateTime.now();
        return NotificationDeadLetter.builder().
                id(id).
                eventId(eventId).
                eventType("TICKET_ISSUED").
                orderNumber("ORD-1").
                userId(7L).
                messageJson("{\"message\":\"原始消息\"}").
                errorMessage("boom").
                status(status).
                createTime(now).
                build();
    }

    private static final class FakeDeadLetterRepository extends NotificationTestRepositorySupport<NotificationDeadLetter>
            implements NotificationDeadLetterRepository {

        private final List<NotificationDeadLetter> records = new ArrayList<>();
        private final List<NotificationDeadLetter> upserted = new ArrayList<>();

        private int markReplayedCount;
        private int markResult;
        private int markedExpectedAttempts = -1;
        private int page;
        private int size;

        @Override
        public void upsert(NotificationDeadLetter deadLetter) {
            upserted.add(deadLetter);
        }

        @Override
        public Optional<NotificationDeadLetter> getOptById(Serializable id) {
            return records.stream().filter(record -> record.getId().equals(id)).findFirst();
        }

        @Override
        public PageResult<NotificationDeadLetter> page(int page, int size) {
            this.page = page;
            this.size = size;
            return PageResult.empty(page, size);
        }

        @Override
        public int markReplayed(Long id, int expectedAttempts, LocalDateTime replayedAt) {
            markReplayedCount++;
            markedExpectedAttempts = expectedAttempts;
            return markResult;
        }

        @Override
        public long countPending() {
            return 0;
        }

        @Override
        public long countReplayedBefore(LocalDateTime cutoff) {
            return 0;
        }

        @Override
        public long deleteReplayedBefore(LocalDateTime cutoff) {
            return 0;
        }
    }

    private static final class FakeReplayPublisher implements NotificationReplayPublisher {

        private final List<String> published = new ArrayList<>();
        private String lastMessageJson;
        private boolean fail;

        @Override
        public void publish(String messageId, String messageJson) {
            if (fail) {
                throw new IllegalStateException("broker down");
            }
            published.add(messageId);
            lastMessageJson = messageJson;
        }
    }
}
