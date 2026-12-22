package com.ticket.program.service.impl;

import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.program.entity.Seat;
import com.ticket.program.entity.StockLog;
import com.ticket.program.metrics.StockMetrics;
import com.ticket.program.service.StockService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StockDbServiceTest extends StockFixture {

    private final StockDeductBatcher batcher = mock(StockDeductBatcher.class);
    private final StockService service = new StockServiceImpl(db, batcher, metrics);
    private final StockReleaseRequest cancel = new StockReleaseRequest(1L, 2L, 1, "order");
    private final StockDeductRequest specified =
            new StockDeductRequest(1L, 2L, 1, "order", List.of("1-1"), SeatMode.SPECIFIC, 3L);

    @Test
    void locksBeforeCheckingReplayAndWritesOnlyOnFirstDeduction() {
        var request = order("order", 1);
        var result = service.deduct(request);
        assertEquals(2, result.remainStock());
        assertEquals(BigDecimal.TEN, result.totalAmount());
        var sequence = inOrder(reservations, logs, categories);
        sequence.verify(reservations).lock("order");
        sequence.verify(logs).findByOperationIds(List.of("order:1", "order:2"));
        sequence.verify(categories).deductStock(2L, 1);
        var saved = ArgumentCaptor.forClass(StockLog.class);
        sequence.verify(logs).insert(saved.capture());
        when(logs.findByOperationIds(any())).thenReturn(List.of(saved.getValue()));
        assertEquals(result, service.deduct(request));
        expect(ResultCode.CONFLICT, () -> service.deduct(order("order", 2)));
        verify(categories, times(1)).deductStock(anyLong(), anyInt());
        verify(metrics).countDeduct(StockMetrics.RESULT_ERROR);
        verifyNoInteractions(seats, cache);
    }

    @Test
    void supportsLegacySnapshotButRejectsChangedRequest() {
        StockLog previous = new StockLog(1L, "order", "order:1", 1L, 2L, 1, StockLog.TYPE_DEDUCT,
                2, "NONE", "", null, 3L, null, null, null);
        when(logs.findByOperationIds(any())).thenReturn(List.of(previous));
        assertEquals(BigDecimal.TEN, service.deduct(StockDeductRequest.noSeat(1L, 2L, 1, "order")).unitPrice());
        expect(ResultCode.CONFLICT, () -> service.deduct(StockDeductRequest.noSeat(7L, 2L, 1, "order")));
        expect(ResultCode.CONFLICT, () -> service.deduct(StockDeductRequest.noSeat(1L, 7L, 1, "order")));
        expect(ResultCode.CONFLICT, () -> service.deduct(specified));
        expect(ResultCode.CONFLICT, () -> service.deduct(
                new StockDeductRequest(1L, 2L, 1, "order", null, SeatMode.NONE, 4L)));
        verify(categories, never()).deductStock(anyLong(), anyInt());
    }

    @Test
    void autoSelectionSkipsSoldAndPrefersSameRow() {
        when(layout.ensureLocked(program, category)).thenReturn(List.of(seat(2, 3), seat(1, 4),
                seat(1, 5).withStatus(Seat.SOLD, "other"), seat(2, 2), seat(1, 1)));
        when(seats.lockSeats(2L, 3L, List.of("2-2", "2-3"), "order")).thenReturn(2);
        var request = new StockDeductRequest(1L, 2L, 2, "order", null, SeatMode.AUTO, 3L);
        var result = service.deduct(request);
        assertEquals(List.of("2-2", "2-3"), result.seats().stream().map(SeatDTO::seatNo).toList());
        assertTrue(result.seats().stream().allMatch(item -> item.status() == Seat.LOCKED));
        verify(cache).enqueue(2L, 3L);
        when(layout.ensureLocked(program, category)).thenReturn(List.of(seat(1, 1), seat(2, 2)));
        when(seats.lockSeats(2L, 3L, List.of("1-1", "2-2"), "order")).thenReturn(2);
        assertEquals(2, service.deduct(request).seats().size());
        when(layout.ensureLocked(program, category)).thenReturn(List.of(seat(1, 1)));
        expect(ResultCode.STOCK_NOT_ENOUGH, () -> service.deduct(request));
    }

    @Test
    void preloadsOnlyRequestedSeatsBeforeLockAndPreservesBuyerOrder() {
        var numbers = List.of("2-2", "1-1");
        var request = new StockDeductRequest(1L, 2L, 2, "order", numbers, SeatMode.SPECIFIC, 3L);
        when(seats.findSpecific(1L, 2L, 3L, numbers)).thenReturn(List.of(seat(1, 1), seat(2, 2)));
        when(seats.lockSeats(2L, 3L, numbers, "order")).thenReturn(2);

        var result = service.deduct(request);

        assertEquals(numbers, result.seats().stream().map(SeatDTO::seatNo).toList());
        var calls = inOrder(seats, categories, logs, cache);
        calls.verify(seats).findSpecific(1L, 2L, 3L, numbers);
        calls.verify(categories).findByIdForUpdate(2L);
        calls.verify(categories).deductStock(2L, 2);
        calls.verify(seats).lockSeats(2L, 3L, numbers, "order");
        calls.verify(logs).insert(any());
        calls.verify(cache).enqueue(2L, 3L);
        verifyNoInteractions(layout);
    }

    @Test
    void partialClaimAfterPreloadAbortsAndDoesNotPublish() {
        var numbers = List.of("1-1", "2-2");
        var request = new StockDeductRequest(1L, 2L, 2, "order", numbers, SeatMode.SPECIFIC, 3L);
        when(seats.findSpecific(1L, 2L, 3L, numbers)).thenReturn(List.of(seat(1, 1), seat(2, 2)));
        when(seats.lockSeats(2L, 3L, numbers, "order")).thenReturn(1);
        expect(ResultCode.CONFLICT, () -> service.deduct(request));
        verify(logs, never()).insert(any());
        verifyNoInteractions(cache, layout);
    }

    @Test
    void layoutInitializationLocksOnlyWhenCallerHasNotLockedCategory() {
        var mapper = mock(com.ticket.program.mapper.TicketCategoryMapper.class);
        var initializer = new SeatLayoutInitializer(seats, mapper);
        var generated = initializer.ensureLocked(program, category);
        assertEquals(10, generated.size());
        assertEquals("2-001-001", generated.getFirst().seatNo());
        verifyNoInteractions(mapper);
        verify(seats).batchInsert(generated);
        when(seats.findByProgramAndCategory(1L, 2L)).thenReturn(generated);
        assertSame(generated, initializer.ensure(program, category));
        verify(mapper).lockById(2L);
        verify(seats, times(1)).batchInsert(any());
    }

    @Test
    void specificSeatConflictsMustAbortBeforeLogAndCache() {
        expect(ResultCode.CONFLICT, () -> service.deduct(specified));
        when(layout.ensureLocked(program, category)).thenReturn(List.of(seat(1, 1)));
        expect(ResultCode.CONFLICT, () -> service.deduct(specified));
        verify(logs, never()).insert(any());
        verifyNoInteractions(cache);
        when(seats.lockSeats(2L, 3L, List.of("1-1"), "order")).thenReturn(1);
        service.deduct(specified);
        when(logs.findByOperationIds(any())).thenReturn(List.of(deduction("order", "1-1")));
        when(seats.findByProgramAndCategory(1L, 2L)).thenReturn(List.of(seat(1, 1)));
        assertEquals(1, service.deduct(specified).seats().size());
        when(logs.findByOperationIds(any())).thenReturn(List.of(deduction("order", "1-2")));
        expect(ResultCode.CONFLICT, () -> service.deduct(specified));
        verify(cache).enqueue(2L, 3L);
    }

    @Test
    void conditionalDeductUsesPostUpdateRemainingAndFallsBackForLegacy() {
        var conditional = orderStock(true);
        when(categories.deductAvailableStock(eq(2L), eq(1L), eq(3L), eq(1), any())).thenReturn(1, 0);
        assertEquals(3, conditional.deduct(order("order", 1), SeatMode.NONE).remainStock());
        expect(ResultCode.STOCK_NOT_ENOUGH, () -> conditional.deduct(order("failed", 1), SeatMode.NONE));
        conditional.deduct(StockDeductRequest.noSeat(1L, 2L, 1, "legacy"), SeatMode.NONE);
        verify(categories).findByIdForUpdate(2L);
        verifyNoInteractions(cache);
    }

    @Test
    void conditionalPathNeverBypassesSeatSelectionOrProgramSaleStatus() {
        var conditional = orderStock(true);
        when(programs.findById(1L)).thenReturn(Optional.of(program.toBuilder().status(2).build()));
        expect(ResultCode.PROGRAM_OFF_SALE, () -> conditional.deduct(specified, SeatMode.SPECIFIC));
        verify(categories, never()).deductAvailableStock(any(), any(), any(), anyInt(), any());
        verify(categories, never()).deductStock(anyLong(), anyInt());
    }

    @Test
    void batchOnlyAcceptsNoSeatAndPropagatesFailures() {
        when(batcher.isEnabled()).thenReturn(true);
        var request = new StockDeductRequest(1L, 2L, 1, "order", null, null);
        when(batcher.deduct(request)).thenThrow(new IllegalStateException("rollback"));
        assertThrows(IllegalStateException.class, () -> service.deduct(request));
        verify(metrics).countDeduct(StockMetrics.RESULT_ERROR);
        when(categories.deductStock(2L, 1)).thenReturn(0);
        expect(ResultCode.STOCK_NOT_ENOUGH, () -> service.deduct(specified));
        verify(metrics).countDeduct(StockMetrics.RESULT_NOT_ENOUGH);
        verify(batcher).deduct(request);
    }

    @Test
    void releasedReservationOrLogPreventsLateDeductionAndDoubleRelease() {
        service.release(cancel);
        verify(reservations).markReleased("order");
        when(reservations.isReleased("order")).thenReturn(true);
        service.release(cancel);
        expect(ResultCode.CONFLICT, () -> service.deduct(order("order", 1)));
        when(reservations.isReleased("order")).thenReturn(false);
        when(logs.findByOperationIds(any())).thenReturn(List.of(release("order")));
        service.release(cancel);
        expect(ResultCode.CONFLICT, () -> service.deduct(order("order", 1)));
        verify(logs, never()).insert(any());
        verifyNoInteractions(seats, cache);
    }

    @Test
    void releaseOnlyRestoresOutstandingStockAndTriggersSeatRefresh() {
        var previous = deduction("order", "1-1");
        when(logs.findByOperationIds(any())).thenReturn(List.of(previous));
        when(logs.findByOrderNumber("order")).thenReturn(List.of(previous));
        service.release(cancel);
        verify(categories).increaseStock(2L, 1);
        verify(seats).releaseSeats("order");
        verify(logs).insert(argThat(entry -> entry.operationId().equals("order:2") && entry.quantity() == 1));
        verify(cache).enqueue(2L, 3L);
        when(logs.findByOrderNumber("order")).thenReturn(List.of(previous, release("order")));
        service.release(cancel);
        verify(categories, times(1)).increaseStock(2L, 1);
    }

    @Test
    void releaseRefusesToExceedCapacity() {
        var previous = deduction("order", "");
        when(logs.findByOperationIds(any())).thenReturn(List.of(previous));
        when(logs.findByOrderNumber("order")).thenReturn(List.of(previous));
        when(categories.increaseStock(2L, 1)).thenReturn(0, 1);
        expect(ResultCode.CONFLICT, () -> service.release(cancel));
        verify(reservations, never()).markReleased(any());
        verify(metrics).countRelease(StockMetrics.RESULT_ERROR);
        service.release(cancel);
        verify(reservations).markReleased("order");
        verifyNoInteractions(seats, cache);
    }

    @Test
    void confirmRequiresUnreleasedSeatAndRefreshesOnlyAfterTransition() {
        when(logs.findByOperationId("order:1")).thenReturn(Optional.of(deduction("order", ""))).
                thenReturn(Optional.of(deduction("order", "1-1")));
        service.confirmSeats("order");
        when(reservations.isReleased("order")).thenReturn(true, false);
        service.confirmSeats("order");
        verifyNoInteractions(seats);
        when(seats.confirmSeats("order")).thenReturn(1, 0);
        service.confirmSeats("order");
        service.confirmSeats("order");
        verify(cache).enqueue(2L, 3L);
    }
}
