package com.ticket.program.service.impl;

import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.program.metrics.StockMetrics;
import com.ticket.program.service.StockBatchDeductionService;
import com.ticket.program.service.TicketStockService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StockTransactionTest extends StockFixture {

    @EnableTransactionManagement
    static class Transactions {
    }

    @Test
    void orderBatchAndTicketWritesUseIndependentReadCommittedTransactions() {
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(Transactions.class);
            context.registerBean(PlatformTransactionManager.class, () -> manager);
            context.registerBean(StockDbService.class, () -> db);
            context.registerBean(StockBatchDeductionServiceImpl.class, () ->
                    new StockBatchDeductionServiceImpl(inventory, categories, logs, reservations, shows));
            context.registerBean(TicketStockTransaction.class, () ->
                    new TicketStockTransaction(inventory, categories, logs, seats, reservations, cache, shows));
            context.registerBean(TicketStockServiceImpl.class);
            context.registerBean(StockMetrics.class, () -> metrics);
            context.refresh();

            var orders = context.getBean(StockDbService.class);
            var batch = context.getBean(StockBatchDeductionService.class);
            var tickets = context.getBean(TicketStockService.class);
            orders.deduct(order("a", 1), SeatMode.NONE);
            doThrow(new IllegalStateException("log write failed")).when(logs).insertAll(any());
            assertThrows(IllegalStateException.class, () -> batch.deductBatch(List.of(order("b", 1)), SeatMode.NONE));
            var ticket = new TicketStockDeductRequest(1L, 2L, 3L, 1, "order", "change", null);
            tickets.ticketDeduct(ticket);
            when(categories.deductStock(2L, 1)).thenReturn(0);
            expect(ResultCode.STOCK_NOT_ENOUGH, () -> tickets.ticketDeduct(ticket));

            verify(manager, times(4)).getTransaction(argThat(definition ->
                    definition.getIsolationLevel() == TransactionDefinition.ISOLATION_READ_COMMITTED));
            var sequence = inOrder(manager, metrics);
            sequence.verify(manager).commit(any());
            sequence.verify(manager).rollback(any());
            sequence.verify(manager).commit(any());
            sequence.verify(metrics).countDeduct(StockMetrics.RESULT_SUCCESS);
            sequence.verify(manager).rollback(any());
            sequence.verify(metrics).countDeduct(StockMetrics.RESULT_NOT_ENOUGH);
        }
    }
}
