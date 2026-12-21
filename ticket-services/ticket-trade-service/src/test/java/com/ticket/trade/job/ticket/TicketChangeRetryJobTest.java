package com.ticket.trade.job.ticket;

import com.ticket.trade.entity.ticket.TicketChange;
import com.ticket.trade.repository.ticket.TicketChangeRepository;
import com.ticket.trade.service.ticket.TicketChangePaymentService;
import com.ticket.trade.service.ticket.TicketChangeRefundService;
import com.ticket.trade.service.ticket.TicketChangeService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.Mockito.*;

class TicketChangeRetryJobTest {

    @Test
    void failedChangeDoesNotBlockPendingPaymentsOrRefunds() {
        var changes = mock(TicketChangeRepository.class);
        var workflow = mock(TicketChangeService.class);
        var payments = mock(TicketChangePaymentService.class);
        var refunds = mock(TicketChangeRefundService.class);
        var processing = TicketChange.builder().changeNo("processing").build();
        var pending = TicketChange.builder().changeNo("pending").build();
        var refund = TicketChange.builder().changeNo("refund").build();
        when(changes.findDue(any(), eq(100))).thenReturn(List.of(processing));
        when(changes.findPendingPay(any(), eq(100))).thenReturn(List.of(pending));
        when(changes.findRefundDue(any(), eq(100))).thenReturn(List.of(refund));
        doThrow(new IllegalStateException("模拟改签任务失败")).when(workflow).process(processing);

        new TicketChangeRetryJob(changes, workflow, payments, refunds).retry();

        verify(workflow).process(processing);
        verify(payments).pollPendingPay(pending);
        verify(refunds).processRefund(refund);
        verifyNoMoreInteractions(workflow, payments, refunds);
    }
}
