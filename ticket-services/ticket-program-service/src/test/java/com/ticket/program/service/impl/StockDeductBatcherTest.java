package com.ticket.program.service.impl;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.dto.StockDeductOutcome;
import com.ticket.program.service.StockBatchDeductionService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StockDeductBatcherTest {

    private final StockBatchDeductionService batch = mock(StockBatchDeductionService.class);
    private final StockDbService db = mock(StockDbService.class);
    private final StockDeductRequest first = StockDeductRequest.noSeat(1L, 2L, 1, "a");
    private final StockDeductRequest second = StockDeductRequest.noSeat(1L, 2L, 1, "b");
    private final StockDeductResult result = new StockDeductResult("a", 2L, BigDecimal.TEN,
            BigDecimal.TEN, 0, List.of(), SeatMode.NONE, 3L, null, "A");

    private StockDeductBatcher batcher(boolean enabled, int size, long linger, long timeout) {
        return new StockDeductBatcher(db, batch, enabled, size, 1, linger, timeout);
    }

    @Test
    void disabledWorkerAndInterruptedWaitDoNotReportSuccess() {
        var batcher = batcher(false, 1, 0, 1);
        batcher.start();
        try {
            assertFalse(batcher.isEnabled());
            var error = assertThrows(BusinessException.class, () -> batcher.deduct(first));
            assertEquals(ResultCode.SERVICE_UNAVAILABLE.getCode(), error.getCode());
            Thread.currentThread().interrupt();
            assertThrows(BusinessException.class, () -> batcher.deduct(first));
            assertTrue(Thread.currentThread().isInterrupted());
            verifyNoInteractions(db, batch);
        } finally {
            Thread.interrupted();
            batcher.stop();
        }
    }

    @Test
    void rollsBackBatchFailureToCallerThenProcessesNextOrder() {
        var batcher = batcher(true, 4, 1000, 5000);
        when(batch.deductBatch(List.of(first), SeatMode.NONE)).
                thenThrow(new IllegalStateException("rollback")).
                thenReturn(List.of(StockDeductOutcome.success(result)));
        batcher.start();
        try {
            assertTrue(batcher.isEnabled());
            assertThrows(IllegalStateException.class, () -> batcher.deduct(first));
            assertEquals(result, batcher.deduct(first));
        } finally {
            batcher.stop();
        }
    }

    @Test
    void duplicatesReplayThroughSingleOrderAndFailuresStayIsolated() throws Exception {
        var batcher = batcher(true, 4, 0, 10000);
        when(batch.deductBatch(List.of(first, second), SeatMode.NONE)).thenReturn(List.of(
                StockDeductOutcome.success(result),
                StockDeductOutcome.failure(ResultCode.STOCK_NOT_ENOUGH.getCode(), "售罄")));
        when(db.deduct(first, SeatMode.NONE)).thenReturn(result);
        when(db.deduct(second, SeatMode.NONE)).thenThrow(new BusinessException(ResultCode.STOCK_NOT_ENOUGH));
        try {
            var success = enqueue(batcher, first);
            var shortage = enqueue(batcher, second);
            var replay = enqueue(batcher, first);
            var replayFailure = enqueue(batcher, second);
            batcher.start();
            assertEquals(result, success.get(5, TimeUnit.SECONDS));
            assertEquals(result, replay.get(5, TimeUnit.SECONDS));
            for (var failed : List.of(shortage, replayFailure)) {
                var error = assertThrows(ExecutionException.class, () -> failed.get(5, TimeUnit.SECONDS));
                assertEquals(ResultCode.STOCK_NOT_ENOUGH.getCode(),
                        assertInstanceOf(BusinessException.class, error.getCause()).getCode());
            }
            verify(batch).deductBatch(List.of(first, second), SeatMode.NONE);
            verify(db).deduct(first, SeatMode.NONE);
            verify(db).deduct(second, SeatMode.NONE);
        } finally {
            batcher.stop();
        }
    }

    /** 启动批处理线程前逐个等待生产者进入 Future.get，固定批次边界与入队顺序。 */
    private FutureTask<StockDeductResult> enqueue(StockDeductBatcher batcher, StockDeductRequest request)
            throws InterruptedException {
        var task = new FutureTask<>(() -> batcher.deduct(request));
        Thread caller = Thread.ofPlatform().daemon().start(task);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (caller.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        assertEquals(Thread.State.TIMED_WAITING, caller.getState());
        return task;
    }
}
