package com.ticket.trade.service.impl.ticket;

import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.config.ticket.TicketProperties;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.entity.ticket.TicketChange;
import com.ticket.trade.repository.ticket.TicketChangeRepository;
import com.ticket.trade.repository.ticket.TicketRepository;
import com.ticket.trade.service.order.OrderRefundService;
import com.ticket.trade.service.ticket.TicketChangePaymentService;
import com.ticket.trade.service.ticket.TicketChangeQueryService;
import com.ticket.trade.service.ticket.TicketChangeRefundService;
import com.ticket.trade.service.ticket.TicketChangeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** 用可控的远程返回值与条件更新结果，验证改签各阶段的副作用和恢复入口。 */
class TicketChangeRecoveryTest {

    private final TicketRepository tickets = mock(TicketRepository.class);
    private final TicketChangeRepository changes = mock(TicketChangeRepository.class);
    private final TicketChangePersistenceService persistence = mock(TicketChangePersistenceService.class);
    private final ProgramClient program = mock(ProgramClient.class);
    private final PayClient pay = mock(PayClient.class);
    private final QuotaReservationService quota = mock(QuotaReservationService.class);
    private final OrderRefundService ledger = mock(OrderRefundService.class);
    private final TicketChangeQueryService ticketChangeQueryService =
            new TicketChangeQueryServiceImpl(tickets, changes, program);
    private final TicketChangeRefundService ticketChangeRefundService =
            new TicketChangeRefundServiceImpl(changes, persistence, pay, ledger);
    private final TicketChangeService service = new TicketChangeServiceImpl(tickets, changes, persistence,
            program, quota, new TicketProperties(), pay, ledger, ticketChangeRefundService);
    private final TicketChangePaymentService ticketChangePaymentService =
            new TicketChangePaymentServiceImpl(changes, persistence, program, pay, service);
    private final LocalDateTime future = LocalDateTime.now().plusDays(5);
    private final Ticket ticket = Ticket.builder().
            ticketCode("T1").orderNumber("ORD1").ticketUserId(2L).userId(1L).
            programId(3L).showTimeId(4L).showTime(future).categoryId(5L).
            categoryName("VIP").price(BigDecimal.TEN).status(Ticket.STATUS_VALID).build();
    private final TicketChange change = TicketChange.builder().
            id(7L).changeNo("C1").ticketCode("T1").ticketId(8L).orderNumber("ORD1").
            userId(1L).programId(3L).fromShowTimeId(4L).toShowTimeId(6L).
            fromCategoryId(5L).toCategoryId(9L).status(TicketChange.STATUS_PROCESSING).build();
    private final PayBillDTO paid = new PayBillDTO(10L, "P1", "ORD1", 1L, BigDecimal.ONE, "MOCK",
            PayStatus.PAID.getCode(), "trade", LocalDateTime.now(), LocalDateTime.now(), "mock://P1");

    @BeforeEach
    void setup() {
        ticket.setId(8L);
        when(changes.reload(any())).thenCallRealMethod();
        when(tickets.findByTicketCode("T1")).thenReturn(Optional.of(ticket));
        when(changes.findByChangeNo("C1")).thenReturn(Optional.of(change));
        when(program.listShowTimes(3L)).thenReturn(Result.ok(List.of(
                new ShowTimeDTO(4L, 3L, future, 0), new ShowTimeDTO(6L, 3L, future.plusDays(1), 1))));
        when(program.listCategories(3L)).thenReturn(Result.ok(List.of(
                new TicketCategoryDTO(9L, 3L, "VIP", BigDecimal.TEN, 10, 4, 1, 6L))));
        when(program.deductTicketStock(any())).thenReturn(Result.ok(null));
        when(program.releaseTicketStock(any())).thenReturn(Result.ok());
    }

    @Test
    void cannotReadOrApplyChangesBelongingToAnotherUser() {
        assertThat(ticketChangeQueryService.getOwnedChange("C1", 1L)).isSameAs(change);
        assertThatThrownBy(() -> ticketChangeQueryService.getOwnedChange("C1", 2L)).
                isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> ticketChangeQueryService.getOwnedChange("absent", 1L)).
                isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> ticketChangeQueryService.listChangeOptions("T1", 2L)).
                isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> ticketChangeQueryService.listChangeOptions("absent", 1L)).
                isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.requestChange("T1", 2L, 6L, 9L, null, null)).
                isInstanceOf(BusinessException.class);
        verifyNoInteractions(program, persistence);
    }

    @Test
    void optionsFilterClosedShowsAndMissingCatalog() {
        assertThat(ticketChangeQueryService.listChangeOptions("T1", 1L)).singleElement().
                satisfies(option -> assertThat(option.showTimeId()).isEqualTo(6L));
        when(program.listCategories(3L)).thenReturn(Result.ok(null));
        assertThat(ticketChangeQueryService.listChangeOptions("T1", 1L)).isEmpty();
        when(program.listShowTimes(3L)).thenReturn(Result.ok(null));
        assertThat(ticketChangeQueryService.listChangeOptions("T1", 1L)).isEmpty();
        ticket.setStatus(Ticket.STATUS_USED);
        assertThat(ticketChangeQueryService.listChangeOptions("T1", 1L)).isEmpty();
        verify(program, times(3)).listShowTimes(3L);
    }

    @Test
    void repeatedRequestReturnsExistingChangeWithoutReservingAgain() {
        ticket.setStatus(Ticket.STATUS_CHANGING);
        when(changes.findLatestByTicketId(8L)).thenReturn(Optional.of(change));
        assertThat(service.requestChange("T1", 1L, 6L, 9L, null, null)).isSameAs(change);
        verifyNoInteractions(quota, program, persistence);
    }

    @Test
    void invalidShowsSeatsAndPriceCannotFreezeTicket() {
        assertRejected(null, 9L, null);
        assertRejected(4L, 9L, null);
        assertRejected(6L, 5L, null);
        assertRejected(6L, 9L, List.of("A"));
        ticket.setSeatNo("A");
        assertRejected(6L, 9L, List.of());
        assertRejected(6L, 9L, List.of("B", "B"));
        ticket.setPrice(null);
        assertRejected(6L, 9L, List.of("B"));
        ticket.setPrice(BigDecimal.ONE.negate());
        assertRejected(6L, 9L, List.of("B"));
        assertRejected(6L, null, List.of("B"));
        when(program.listCategories(3L)).thenReturn(Result.ok(null));
        assertRejected(6L, 9L, List.of("B"));
        verifyNoInteractions(persistence, quota);
    }

    private void assertRejected(Long show, Long category, List<String> seats) {
        assertThatThrownBy(() -> service.requestChange("T1", 1L, show, category, seats, null)).
                isInstanceOf(BusinessException.class);
    }

    @Test
    void legacyRequestMatchesCategoryAndUsesServerSeatSnapshot() {
        ticket.setSeatNo("A");
        ticket.setChangeCount(null);
        var seat = new SeatDTO(1L, "B", 2, 3, "看台", BigDecimal.TEN, 2);
        var result = new StockDeductResult("ORD1", 9L, BigDecimal.TEN, BigDecimal.TEN,
                3, List.of(seat), null, 6L, future, "VIP");
        when(program.deductTicketStock(any())).thenReturn(Result.ok(result));
        var accepted = service.requestChange("T1", 1L, 6L, null, List.of(" B "), null);
        assertThat(accepted.getToCategoryId()).isEqualTo(9L);
        assertThat(accepted.getToSeatNo()).isEqualTo("B");
        verify(changes).updateToSeatInfo(isNull(), eq("看台-02排-03座"));
        verify(program).deductTicketStock(argThat(req -> req.seatNos().equals(List.of("B"))));
    }

    @Test
    void stockRejectionRestoresTicketButUnknownResultKeepsItFrozen() {
        when(program.deductTicketStock(any())).thenReturn(Result.fail(ResultCode.STOCK_NOT_ENOUGH)).
                thenThrow(new IllegalStateException("timeout"));
        service.process(change);
        verify(persistence).fail(eq(change), any(), any());
        change.setRetryCount(null);
        service.process(change);
        verify(changes).markRetry(eq(7L), eq(1), any(), contains("timeout"));
        verifyNoMoreInteractions(persistence);
        verify(program, never()).releaseTicketStock(any());
    }

    @Test
    void paidQuotaConflictRequiresRetryBeforeReleasingOriginalStock() {
        doThrow(new BusinessException(ResultCode.CONFLICT), new IllegalStateException("disconnected")).
                when(quota).migrateForChange(any(), any(), any(), any(), anyInt(), anyInt());
        change.setPriceDiff(BigDecimal.ONE);
        change.setPaidTime(LocalDateTime.now());
        service.process(change);
        service.process(change);
        verify(changes, times(2)).markRetry(eq(7L), eq(1), any(), contains("迁移限购额度失败"));
        verifyNoInteractions(program, persistence, ledger);
    }

    @Test
    void unpaidQuotaConflictCompensatesTargetOnly() {
        doThrow(new BusinessException(ResultCode.CONFLICT)).
                when(quota).migrateForChange(any(), any(), any(), any(), anyInt(), anyInt());
        change.setToSeatNo("B");
        service.process(change);
        verify(program).releaseTicketStock(argThat(req -> req.operationId().equals("CHDR-C1")
                && req.seatNos().equals(List.of("B"))));
        verify(persistence).fail(eq(change), contains("迁移限购额度失败"), any());
        verifyNoInteractions(ledger);
    }

    @Test
    void failedPaymentCreationDistinguishesRejectionFromUncertainOutcome() {
        change.setPriceDiff(BigDecimal.ONE);
        when(pay.createChangePayment(any())).thenThrow(new IllegalStateException("timeout")).
                thenReturn(Result.ok(null)).thenReturn(Result.fail(ResultCode.CONFLICT));
        service.process(change);
        service.process(change);
        verify(changes, times(2)).markRetry(eq(7L), eq(1), any(), contains("支付单待重试"));
        verify(program, never()).releaseTicketStock(any());
        service.process(change);
        verify(program).releaseTicketStock(argThat(req -> "CHDR-C1".equals(req.operationId())));
        verify(persistence).fail(eq(change), contains("创建改签补款支付单失败"), any());
    }

    @Test
    void failedStateWriteAfterBillCreationSchedulesReplay() {
        change.setPriceDiff(BigDecimal.ONE);
        when(pay.createChangePayment(any())).thenReturn(Result.ok(paid));
        when(changes.markPendingPay(eq(7L), eq("MOCK"), eq("P1"), any(), any())).
                thenThrow(new IllegalStateException("db")).thenReturn(0);
        service.process(change);
        service.process(change);
        verify(changes).markRetry(eq(7L), eq(1), any(), contains("db"));
        verifyNoInteractions(persistence);
    }

    @Test
    void stockAndTicketWriteFailuresDoNotTriggerSupplementLedger() {
        when(changes.updateToSeatInfo(any(), any())).thenThrow(new IllegalStateException("seat")).thenReturn(1);
        when(program.releaseTicketStock(any())).thenThrow(new IllegalStateException("release")).thenReturn(Result.ok());
        doThrow(new IllegalStateException("ticket")).when(persistence).complete(any(), any(), any());
        service.process(change);
        service.process(change);
        service.process(change);
        verify(changes).markRetry(eq(7L), eq(1), any(), contains("保存目标座位信息失败"));
        verify(changes).markRetry(eq(7L), eq(1), any(), contains("释放原场次库存失败"));
        verify(changes).markRetry(eq(7L), eq(1), any(), contains("改签票面落库失败"));
        verifyNoInteractions(ledger);
    }

    @Test
    void queryIsOptionalAndPollingOutageDoesNotCancelExpiredPayment() {
        assertThat(ticketChangePaymentService.queryPayBill(null)).isNull();
        assertThat(ticketChangePaymentService.queryPayBill(change)).isNull();
        change.setStatus(TicketChange.STATUS_PENDING_PAY);
        change.setPayBillNo("P1");
        change.setPayExpireAt(LocalDateTime.now().minusSeconds(1));
        when(pay.getByOutOrderNo("P1")).thenReturn(Result.ok(paid)).thenThrow(new IllegalStateException("timeout"));
        assertThat(ticketChangePaymentService.queryPayBill(change)).isSameAs(paid);
        assertThat(ticketChangePaymentService.queryPayBill(change)).isNull();
        ticketChangePaymentService.pollPendingPay(change);
        verify(changes).markPendingRetry(eq(7L), eq(1), any(), contains("timeout"));
        verifyNoInteractions(persistence, program);
    }

    @Test
    void onlyPendingPaymentIsPolledAndTimeoutCompensationCanBeRetried() {
        ticketChangePaymentService.pollPendingPay(null);
        ticketChangePaymentService.pollPendingPay(change);
        verifyNoInteractions(pay);
        change.setStatus(TicketChange.STATUS_PENDING_PAY);
        change.setPayBillNo("P1");
        when(pay.getByOutOrderNo("P1")).thenReturn(Result.ok(null));
        ticketChangePaymentService.pollPendingPay(change);
        verify(changes).markPendingRetry(eq(7L), eq(0), any(), eq(""));
        change.setPayExpireAt(LocalDateTime.now().minusSeconds(10));
        when(program.releaseTicketStock(any())).thenThrow(new IllegalStateException("release")).thenReturn(Result.ok());
        doThrow(new IllegalStateException("cancel")).when(persistence).cancelPending(any(), any(), any());
        ticketChangePaymentService.pollPendingPay(change);
        ticketChangePaymentService.pollPendingPay(change);
        verify(changes).markPendingRetry(eq(7L), eq(1), any(), contains("release"));
        verify(changes).markPendingRetry(eq(7L), eq(1), any(), contains("cancel"));
        verifyNoInteractions(ledger);
    }

    @Test
    void lostPaidUpdateOnlyResumesAlreadyPaidProcessingState() {
        change.setStatus(TicketChange.STATUS_PENDING_PAY);
        change.setPayBillNo("P1");
        when(pay.getByOutOrderNo("P1")).thenReturn(Result.ok(paid));
        var resumed = change.toBuilder().status(TicketChange.STATUS_PROCESSING).
                paidTime(LocalDateTime.now()).priceDiff(BigDecimal.ONE).build();
        when(changes.findByChangeNo("C1")).thenReturn(Optional.of(change)).thenReturn(Optional.of(resumed));
        ticketChangePaymentService.pollPendingPay(change);
        verifyNoInteractions(ledger);
        ticketChangePaymentService.pollPendingPay(change);
        verify(ledger).applyChangeSupplement(argThat(entry -> entry.amount().equals(BigDecimal.ONE)));
        verify(program, never()).deductTicketStock(any());
    }

    @Test
    void ignoresNonRefundableStatesAndRetriesLateChecksWithoutRecordingRevenue() {
        ticketChangeRefundService.processRefund(null);
        ticketChangeRefundService.processRefund(change);
        change.setStatus(TicketChange.STATUS_SUCCESS);
        ticketChangeRefundService.processRefund(change);
        change.setPriceDiff(null);
        ticketChangeRefundService.processRefund(change);
        change.setStatus(TicketChange.STATUS_FAILED);
        ticketChangeRefundService.processRefund(change);
        verifyNoInteractions(pay);
        change.setPayBillNo("P1");
        when(pay.getByOutOrderNo("P1")).thenReturn(Result.ok(null)).
                thenThrow(new IllegalStateException("timeout")).thenReturn(Result.ok(paid));
        when(changes.markRefundInitiated(eq(7L), any(), any(), any())).
                thenThrow(new IllegalStateException("db"));
        ticketChangeRefundService.processRefund(change);
        ticketChangeRefundService.processRefund(change);
        ticketChangeRefundService.processRefund(change);
        verify(changes, times(3)).scheduleLateCheck(eq(7L), eq(1), any());
        verify(pay, never()).refund(any());
        verifyNoInteractions(ledger);
    }

    @Test
    void invalidLateAmountsStopBeforePayment() {
        var late = change.toBuilder().status(TicketChange.STATUS_FAILED).payBillNo("P1").
                refundPurpose(TicketChange.REFUND_PURPOSE_LATE_PAYMENT).
                refundStatus(TicketChange.REFUND_STATUS_PROCESSING).build();
        ticketChangeRefundService.processRefund(late);
        late.setPriceDiff(BigDecimal.ONE.negate());
        ticketChangeRefundService.processRefund(late);
        late.setPriceDiff(null);
        ticketChangeRefundService.processRefund(late);
        verify(changes, times(3)).markRefundFailed(eq(7L), contains("不合法"));
        verifyNoInteractions(pay, ledger);
    }

    @Test
    void pendingRefundAndLedgerFailureRetryWithSameRequestNumber() {
        var refund = pendingRefund();
        when(pay.refund(any())).thenReturn(Result.ok(null)).
                thenReturn(Result.ok(new RefundBillDTO(1L, "R1", 2L, BigDecimal.TEN,
                        RefundBillDTO.STATUS_PROCESSING, null))).
                thenReturn(Result.ok(new RefundBillDTO(1L, "R1", 2L, BigDecimal.TEN,
                        RefundBillDTO.STATUS_SUCCESS, LocalDateTime.now())));
        doThrow(new IllegalStateException("db")).when(ledger).applyChangeRefund(any());
        ticketChangeRefundService.processRefund(refund);
        ticketChangeRefundService.processRefund(refund);
        ticketChangeRefundService.processRefund(refund);
        verify(changes).markRefundRetry(eq(7L), eq(1), any(), contains("未返回退款单"));
        verify(changes).markRefundRetry(eq(7L), eq(0), any(), contains("退款处理中"));
        verify(changes).markRefundRetry(eq(7L), eq(1), any(), contains("落库失败"));
        verify(pay, times(3)).refund(argThat(req -> "R1".equals(req.refundRequestNo())));
        verifyNoInteractions(persistence);
    }

    @Test
    void partialFailureOnlyBooksCreditedAmountAndDoesNotRepeatPaymentOnLedgerSuccess() {
        var refund = pendingRefund();
        when(pay.refund(any())).thenReturn(Result.ok(new RefundBillDTO(1L, "R1", 2L, BigDecimal.TEN,
                RefundBillDTO.STATUS_FAILED, null, false, null, null, null, null, BigDecimal.ONE, true)));
        ticketChangeRefundService.processRefund(refund);
        var ordered = inOrder(ledger, persistence);
        ordered.verify(ledger).applyChangeRefund(argThat(entry -> entry.amount().equals(BigDecimal.ONE)
                && "R1".equals(entry.bizNo())));
        ordered.verify(persistence).failChangeRefund(eq(refund), contains("需人工核对"));
        verify(changes, never()).markRefundRetry(any(), anyInt(), any(), any());
    }

    @Test
    void failedRefundWriteCanBeRetriedWithoutLedgerEntry() {
        var refund = pendingRefund();
        when(pay.refund(any())).thenReturn(Result.ok(new RefundBillDTO(1L, "R1", 2L, BigDecimal.TEN,
                RefundBillDTO.STATUS_FAILED, null, false, null, null, null, "失败", null, true)));
        doThrow(new IllegalStateException("db")).when(persistence).failChangeRefund(eq(refund), any());
        ticketChangeRefundService.processRefund(refund);
        verify(changes).markRefundRetry(eq(7L), eq(1), any(), contains("失败状态落库失败"));
        verifyNoInteractions(ledger);
    }

    private TicketChange pendingRefund() {
        return change.toBuilder().status(TicketChange.STATUS_SUCCESS).priceDiff(BigDecimal.TEN.negate()).
                refundRequestNo("R1").refundPurpose(TicketChange.REFUND_PURPOSE_CHANGE_REFUND).
                refundStatus(TicketChange.REFUND_STATUS_PROCESSING).build();
    }
}
