package com.ticket.program.service.impl;

import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.common.core.api.ResultCode;
import com.ticket.program.entity.Seat;
import com.ticket.program.entity.StockLog;
import com.ticket.program.metrics.StockMetrics;
import com.ticket.program.service.TicketStockService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TicketStockServiceImplTest extends StockFixture {

    private final TicketStockService service = new TicketStockServiceImpl(
            new TicketStockTransaction(inventory, categories, logs, seats, reservations, cache, shows), metrics);

    private TicketStockDeductRequest deduct(List<String> seats) {
        return new TicketStockDeductRequest(1L, 2L, 3L, 1, "order", "change", seats);
    }

    private TicketStockReleaseRequest refund(List<String> seats) {
        return new TicketStockReleaseRequest(1L, 2L, 3L, 1, "order", "refund", seats);
    }

    @Test
    void seatIsSoldThenReplayedWithoutDoubleDeduction() {
        var request = deduct(List.of(" 1-1 "));
        when(seats.sellSeats(2L, 3L, List.of("1-1"), "order")).thenReturn(1);
        when(seats.findByProgramAndCategory(1L, 2L)).thenReturn(List.of(seat(1, 1)));
        var result = service.ticketDeduct(request);
        assertEquals(Seat.SOLD, result.seats().getFirst().status());
        assertEquals(2, result.remainStock());
        var saved = ArgumentCaptor.forClass(StockLog.class);
        verify(logs).insert(saved.capture());
        assertEquals("change", saved.getValue().operationId());
        assertEquals("1-1", saved.getValue().seatInfo());
        when(logs.findByOperationId("change")).thenReturn(Optional.of(saved.getValue()));
        assertEquals(result, service.ticketDeduct(request));
        expect(ResultCode.CONFLICT, () -> service.ticketDeduct(deduct(List.of("1-2"))));
        verify(categories).deductStock(2L, 1);
        verify(cache).enqueue(2L, 3L);
    }

    @Test
    void replayValidatesOperationScopeEvenWithoutSeats() {
        var result = service.ticketDeduct(deduct(null));
        assertTrue(result.seats().isEmpty());
        var saved = ArgumentCaptor.forClass(StockLog.class);
        verify(logs).insert(saved.capture());
        when(logs.findByOperationId("change")).thenReturn(Optional.of(saved.getValue()));
        assertEquals(result, service.ticketDeduct(deduct(null)));
        assertEquals(result, service.ticketDeduct(deduct(List.of())));
        for (var request : List.of(
                new TicketStockDeductRequest(9L, 2L, 3L, 1, "order", "change", null),
                new TicketStockDeductRequest(1L, 9L, 3L, 1, "order", "change", null),
                new TicketStockDeductRequest(1L, 2L, 3L, 2, "order", "change", null),
                new TicketStockDeductRequest(1L, 2L, 9L, 1, "order", "change", null))) {
            expect(ResultCode.CONFLICT, () -> service.ticketDeduct(request));
        }
        verify(categories).deductStock(2L, 1);
        verifyNoInteractions(seats, cache);
    }

    @Test
    void invalidSeatSelectionFailsBeforeDeduction() {
        for (List<String> selection : List.of(List.of(" "), List.of("a", "a"), List.of("a", "b"))) {
            expect(ResultCode.PARAM_ERROR, () -> service.ticketDeduct(deduct(selection)));
        }
        verify(categories, never()).deductStock(anyLong(), anyInt());
        verifyNoInteractions(seats, cache);
    }

    @Test
    void failureDistinguishesSeatConflictAndStockShortage() {
        expect(ResultCode.CONFLICT, () -> service.ticketDeduct(deduct(List.of("1-1"))));
        verify(metrics).countDeduct(StockMetrics.RESULT_ERROR);
        when(categories.deductStock(2L, 1)).thenReturn(0);
        expect(ResultCode.STOCK_NOT_ENOUGH, () -> service.ticketDeduct(deduct(List.of())));
        verify(metrics).countDeduct(StockMetrics.RESULT_NOT_ENOUGH);
        when(reservations.isReleased("order")).thenReturn(true);
        expect(ResultCode.CONFLICT, () -> service.ticketDeduct(deduct(List.of())));
        when(reservations.isReleased("order")).thenThrow(new IllegalStateException("storage unavailable"));
        assertThrows(IllegalStateException.class, () -> service.ticketDeduct(deduct(null)));
        verify(logs, never()).insert(any());
        verifyNoInteractions(cache);
    }

    @Test
    void partialReleaseOnlyReturnsOwnedSeatsAndNeverClosesOrder() {
        var request = refund(List.of("1-1"));
        when(logs.findByOrderNumber("order")).thenReturn(List.of(deduction("order", "1-1")));
        expect(ResultCode.CONFLICT, () -> service.ticketRelease(request));
        verify(logs, never()).insert(any());
        verify(metrics).countRelease(StockMetrics.RESULT_ERROR);
        when(seats.releaseSpecificSeats(2L, 3L, List.of("1-1"), "order")).thenReturn(1);
        service.ticketRelease(request);
        var saved = ArgumentCaptor.forClass(StockLog.class);
        verify(logs).insert(saved.capture());
        assertEquals("refund", saved.getValue().operationId());
        assertEquals(StockLog.TYPE_RELEASE, saved.getValue().type());
        assertEquals("SPECIFIC", saved.getValue().seatMode());
        verify(cache).enqueue(2L, 3L);
        when(logs.findByOperationId("refund")).thenReturn(Optional.of(saved.getValue()));
        service.ticketRelease(request);
        verify(logs, times(1)).insert(any());
        verify(reservations, never()).markReleased(any());
    }

    @Test
    void rejectsMismatchedCategoryAndInsufficientNetQuantity() {
        expect(ResultCode.PARAM_ERROR, () -> service.ticketRelease(
                new TicketStockReleaseRequest(9L, 2L, 3L, 1, "order", "refund", null)));
        expect(ResultCode.PARAM_ERROR, () -> service.ticketRelease(
                new TicketStockReleaseRequest(1L, 2L, 9L, 1, "order", "refund", null)));
        when(logs.findByOrderNumber("order")).thenReturn(List.of(deduction("order", ""), release("order"),
                new StockLog(3L, "order", "another", 1L, 4L, 1, 1, 1, "NONE", "", null, 3L, null, "B", null),
                new StockLog(4L, "order", "other", 1L, 2L, 1, 1, 1, "NONE", "", null, 4L, null, "A", null)));
        expect(ResultCode.CONFLICT, () -> service.ticketRelease(refund(null)));
        when(reservations.isReleased("order")).thenReturn(true);
        service.ticketRelease(refund(null));
        verify(categories, never()).increaseStock(anyLong(), anyInt());
    }

    @Test
    void noSeatRefundRespectsCapacityAndSkipsSeatRefresh() {
        when(logs.findByOrderNumber("order")).thenReturn(List.of(deduction("order", "")));
        when(categories.increaseStock(2L, 1)).thenReturn(0, 1);
        expect(ResultCode.CONFLICT, () -> service.ticketRelease(refund(null)));
        service.ticketRelease(refund(null));
        verify(logs).insert(argThat(entry -> entry.seatMode().equals("NONE") && entry.quantity() == 1));
        verifyNoInteractions(seats, cache);
    }
}
