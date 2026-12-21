package com.ticket.program.service.impl;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.program.entity.StockLog;
import com.ticket.program.entity.TicketCategory;
import com.ticket.program.service.StockBatchDeductionService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StockBatchDeductionServiceImplTest extends StockFixture {

    private final StockBatchDeductionService batch = new StockBatchDeductionServiceImpl(
            inventory, categories, logs, reservations, shows);

    @Test
    void allocatesInRequestOrderButLocksInSortedOrder() {
        var requests = List.of(order("c", 2), order("a", 2), order("b", 1));
        var results = batch.deductBatch(requests, SeatMode.NONE);
        assertEquals(1, results.get(0).result().remainStock());
        assertEquals(ResultCode.STOCK_NOT_ENOUGH.getCode(), results.get(1).errorCode());
        assertEquals(0, results.get(2).result().remainStock());
        var sequence = inOrder(reservations, categories, logs);
        sequence.verify(reservations).lockBatch(List.of("a", "b", "c"));
        sequence.verify(categories).findByIdForUpdate(2L);
        sequence.verify(categories).deductStock(2L, 3);
        sequence.verify(logs).insertAll(argThat(entries -> entries.stream().map(StockLog::operationId).
                toList().equals(List.of("c:1", "b:1"))));
        verifyNoInteractions(cache, seats);
    }

    @Test
    void returnsExistingOutcomesWithoutReallocating() {
        var requests = List.of(order("a", 1), order("b", 1), order("c", 2), order("d", 1));
        when(reservations.findReleased(any())).thenReturn(List.of("b"));
        when(logs.findByOperationIds(any())).thenReturn(List.of(
                deduction("a", ""), deduction("c", ""), release("d")));
        var results = batch.deductBatch(requests, SeatMode.NONE);
        assertEquals("a", results.getFirst().result().orderNumber());
        for (var failed : results.subList(1, 4)) {
            assertEquals(ResultCode.CONFLICT.getCode(), failed.errorCode());
        }
        verify(categories, never()).findByIdForUpdate(any());
        verify(logs, never()).insertAll(any());
    }

    @Test
    void rejectsInvalidBatchBeforeLocks() {
        assertTrue(batch.deductBatch(List.of(), SeatMode.NONE).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> batch.deductBatch(List.of(order("a", 1)), SeatMode.AUTO));
        assertThrows(IllegalArgumentException.class, () -> batch.deductBatch(
                List.of(order("a", 1), StockDeductRequest.noSeat(1L, 5L, 1, "b")), SeatMode.NONE));
        verifyNoInteractions(reservations, logs);
    }

    @Test
    void reportsMissingAndOffSaleItemsWithoutWriting() {
        var requests = List.of(order("a", 1));
        when(programs.findById(1L)).thenReturn(Optional.empty()).thenReturn(Optional.of(program));
        assertEquals(ResultCode.PROGRAM_NOT_FOUND.getCode(),
                batch.deductBatch(requests, SeatMode.NONE).getFirst().errorCode());
        when(categories.findByIdForUpdate(2L)).thenReturn(Optional.empty()).
                thenReturn(Optional.of(new TicketCategory(2L, 1L, "A", BigDecimal.TEN, 10, null, 0, 0, 3L))).
                thenReturn(Optional.of(new TicketCategory(2L, 1L, "A", BigDecimal.TEN, 10, 3, 0, 1, 7L))).
                thenReturn(Optional.of(new TicketCategory(2L, 9L, "A", BigDecimal.TEN, 10, 3, 0, 1, 3L)));
        for (var expected : List.of(ResultCode.PROGRAM_NOT_FOUND, ResultCode.PROGRAM_OFF_SALE,
                ResultCode.PARAM_ERROR, ResultCode.PARAM_ERROR)) {
            assertEquals(expected.getCode(), batch.deductBatch(requests, SeatMode.NONE).getFirst().errorCode());
        }
        verify(categories, never()).deductStock(anyLong(), anyInt());
        verify(logs, never()).insertAll(any());
    }

    @Test
    void lostUpdateOrLogFailureAbortsEntireTransaction() {
        var requests = List.of(order("a", 1), order("b", 1));
        when(categories.deductStock(2L, 2)).thenReturn(0, 1);
        assertThrows(IllegalStateException.class, () -> batch.deductBatch(requests, SeatMode.NONE));
        verify(logs, never()).insertAll(any());
        doThrow(new IllegalStateException("log failure")).when(logs).insertAll(any());
        assertThrows(IllegalStateException.class, () -> batch.deductBatch(requests, SeatMode.NONE));
    }
}
