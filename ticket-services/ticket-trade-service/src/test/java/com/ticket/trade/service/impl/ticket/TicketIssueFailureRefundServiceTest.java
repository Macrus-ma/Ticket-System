package com.ticket.trade.service.impl.ticket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.ChangePayCreateCommand;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.common.core.api.Result;
import com.ticket.trade.config.ticket.TicketProperties;
import com.ticket.trade.entity.notification.NotificationOutboxEvent;
import com.ticket.trade.entity.ticket.QuotaHolder;
import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.repository.notification.NotificationOutboxRepository;
import com.ticket.trade.repository.ticket.QuotaRepository;
import com.ticket.trade.repository.ticket.TicketRefundRepository;
import com.ticket.trade.service.impl.notification.NotificationOutboxService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TicketIssueFailureRefundServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final FakeTicketRefundRepository refunds = new FakeTicketRefundRepository();
    private final FakeQuotaRepository quotaRepository = new FakeQuotaRepository();
    private final FakeOutboxRepository outbox = new FakeOutboxRepository();
    private final FakePayClient payClient = new FakePayClient();
    private final TicketProperties properties = new TicketProperties();
    private TicketAutoRefundPersistenceService persistence;
    private TicketIssueFailureRefundService service;

    @BeforeEach
    void setUp() {
        properties.getIssue().setRefundMaxRetries(2);
        NotificationOutboxService outboxService = new NotificationOutboxService(outbox, objectMapper);
        QuotaReservationService quotaService = new QuotaReservationService(
                quotaRepository, new RiskDecisionRecorder(null, objectMapper));
        persistence = new TicketAutoRefundPersistenceService(refunds, quotaService, outboxService);
        service = new TicketIssueFailureRefundService(refunds, payClient, properties, persistence, null, null);
    }

    @Test
    @DisplayName("自动退款成功时更新退款状态并写入成功通知事件")
    void completesSuccessAndAppendsNotification() {
        TicketRefund refund = newRefund(0);
        payClient.result = Result.ok(refundBill(RefundBillDTO.STATUS_SUCCESS));

        service.process(refund);

        assertThat(refunds.successCalls).isEqualTo(1);
        assertThat(quotaRepository.lookupCount).isEqualTo(1);
        assertThat(outbox.events).hasSize(1);
        NotificationOutboxEvent event = outbox.events.getFirst();
        assertThat(event.getEventType()).isEqualTo("TICKET_AUTO_REFUNDED");
        assertThat(event.getEventId()).isEqualTo("TICKET_AUTO_REFUNDED:AUTO-ORD-1");
        assertThat(event.getMessageJson()).contains("AUTO-ORD-1", "出票超时自动退款");
    }

    @Test
    @DisplayName("支付服务明确退款失败时写入失败通知事件")
    void completesFailureWhenPayServiceRejectsRefund() {
        payClient.result = Result.ok(refundBill(RefundBillDTO.STATUS_FAILED));

        service.process(newRefund(0));

        assertThat(refunds.failureCalls).isEqualTo(1);
        assertThat(outbox.events).hasSize(1);
        assertThat(outbox.events.getFirst().getEventType()).isEqualTo("TICKET_AUTO_REFUND_FAILED");
        assertThat(outbox.events.getFirst().getMessageJson()).contains("支付服务退款失败");
    }

    @Test
    @DisplayName("自动退款重试耗尽后写入最终失败通知事件")
    void completesFailureAfterRetryExhausted() {
        payClient.error = new IllegalStateException("pay service down");

        service.process(newRefund(1));

        assertThat(refunds.failureCalls).isEqualTo(1);
        assertThat(refunds.retryCalls).isZero();
        assertThat(outbox.events).hasSize(1);
        assertThat(outbox.events.getFirst().getEventType()).isEqualTo("TICKET_AUTO_REFUND_FAILED");
        assertThat(outbox.events.getFirst().getMessageJson()).contains("pay service down");
    }

    @Test
    @DisplayName("自动退款失败未到上限时只重试，不提前通知")
    void schedulesRetryWithoutNotification() {
        payClient.error = new IllegalStateException("temporary error");

        service.process(newRefund(0));

        assertThat(refunds.retryCalls).isEqualTo(1);
        assertThat(refunds.failureCalls).isZero();
        assertThat(outbox.events).isEmpty();
    }

    @Test
    @DisplayName("支付服务退款处理中不消耗失败次数也不通知")
    void keepsProcessingWithoutNotification() {
        payClient.result = Result.ok(refundBill(RefundBillDTO.STATUS_PROCESSING));

        service.process(newRefund(0));

        assertThat(refunds.retryCalls).isEqualTo(1);
        assertThat(outbox.events).isEmpty();
    }

    @Test
    @DisplayName("重复完成同一自动退款不会重复写入通知事件")
    void duplicateCompletionDoesNotAppendDuplicateNotification() {
        TicketRefund refund = newRefund(0);
        LocalDateTime now = LocalDateTime.now();

        assertThat(persistence.completeSuccess(refund, now)).isTrue();
        assertThat(persistence.completeSuccess(refund, now)).isFalse();

        assertThat(outbox.events).hasSize(1);
        assertThat(quotaRepository.lookupCount).isEqualTo(1);
    }

    private TicketRefund newRefund(int retryCount) {
        LocalDateTime now = LocalDateTime.now();
        TicketRefund refund = TicketRefund.builder().
                refundNo("AUTO-ORD-1").
                refundType(TicketRefund.TYPE_ISSUE_FAILURE).
                orderNumber("ORD-1").
                userId(7L).
                paidAmount(new BigDecimal("200.00")).
                feeAmount(BigDecimal.ZERO).
                refundAmount(new BigDecimal("200.00")).
                feeRate(BigDecimal.ZERO).
                status(TicketRefund.STATUS_PROCESSING).
                reason("出票超时自动退款").
                retryCount(retryCount).
                nextAttemptAt(now).
                createTime(now).
                build();
        refund.setId(10L);
        return refund;
    }

    private RefundBillDTO refundBill(int status) {
        return new RefundBillDTO(1L, "ORD-1", 2L, new BigDecimal("200.00"), status, LocalDateTime.now());
    }

    private static final class FakeTicketRefundRepository extends TestRepositorySupport<TicketRefund>
            implements TicketRefundRepository {

        private final Set<Long> succeeded = new HashSet<>();
        private final Set<Long> failed = new HashSet<>();
        private int successCalls;
        private int failureCalls;
        private int retryCalls;

        @Override
        public boolean save(TicketRefund refund) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<TicketRefund> findByRefundNo(String refundNo) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<TicketRefund> findByOrderNumberAndType(String orderNumber, int refundType) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<TicketRefund> findLatestByTicketIdAndType(Long ticketId, int refundType) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<TicketRefund> findDue(LocalDateTime now, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int markSuccess(Long id, LocalDateTime completedAt) {
            successCalls++;
            return succeeded.add(id) ? 1 : 0;
        }

        @Override
        public int markFailed(Long id, String failReason, LocalDateTime completedAt) {
            failureCalls++;
            return failed.add(id) ? 1 : 0;
        }

        @Override
        public int markRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason) {
            retryCalls++;
            return 1;
        }
    }

    private static final class FakeOutboxRepository extends TestRepositorySupport<NotificationOutboxEvent>
            implements NotificationOutboxRepository {

        private final List<NotificationOutboxEvent> events = new ArrayList<>();

        @Override
        public boolean save(NotificationOutboxEvent event) {
            events.add(event);
            return true;
        }

        @Override
        public boolean existsByEventId(String eventId) {
            return events.stream().anyMatch(event -> event.getEventId().equals(eventId));
        }

        @Override
        public List<NotificationOutboxEvent> findDue(LocalDateTime now, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean markSent(Long id, String token, LocalDateTime sentAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean markRetry(Long id, String token, LocalDateTime nextRetryAt, String lastError) {
            throw new UnsupportedOperationException();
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
    }

    private static final class FakeQuotaRepository extends TestRepositorySupport<QuotaHolder>
            implements QuotaRepository {

        private int lookupCount;

        @Override
        public List<QuotaHolder> findByOrderNumber(String orderNumber) {
            lookupCount++;
            return List.of();
        }

        @Override
        public boolean save(QuotaHolder holder) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean increaseAccountUsage(Long showTimeId, Long userId, int quantity, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void decreaseAccountUsage(Long showTimeId, Long userId, int quantity) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean increaseIdentityUsage(Long showTimeId, String idHash, int quantity, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void decreaseIdentityUsage(Long showTimeId, String idHash, int quantity) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean transitionState(Long holderId, int fromState, int toState) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void forceConfirmed(Long holderId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int countDistinctUsersByIdHashSince(String idHash, Long currentUserId, LocalDateTime since) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<String> findExpiredHeldOrderNumbers(LocalDateTime now, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int accountUsage(Long showTimeId, Long userId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int identityUsage(Long showTimeId, String idHash) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean migrateHolderShowTime(Long holderId, Long fromShowTimeId, Long toShowTimeId) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakePayClient implements PayClient {

        private Result<RefundBillDTO> result;
        private RuntimeException error;

        @Override
        public Result<PayBillDTO> createPayment(PayCreateCommand command) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<PayBillDTO> getByOrderNumber(String orderNumber) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<PayBillDTO> createChangePayment(ChangePayCreateCommand command) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<PayBillDTO> getByOutOrderNo(String outOrderNo) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<RefundBillDTO> refund(RefundCommand command) {
            if (error != null) {
                throw error;
            }
            return result;
        }

        @Override
        public Result<RefundBillDTO> getRefundByRequestNo(String refundRequestNo) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<PayBillDTO> getBillByOrderNumber(String orderNumber) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<RefundBillDTO> getRefundBillByOrderNumber(String orderNumber) {
            throw new UnsupportedOperationException();
        }
    }
}
