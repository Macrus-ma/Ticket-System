package com.ticket.trade.service.impl.order;

import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.TicketUserBatchQuery;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.exception.BusinessException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderTicketUserServiceTest {

    @Test
    void checksOwnershipAndSeatOrderAtRemoteBoundary() {
        UserClient client = mock();
        var service = new OrderTicketUserService(client, new SimpleMeterRegistry());
        var ids = List.of(12L, 11L);
        var query = new TicketUserBatchQuery(1L, ids);
        var a = new TicketUserDTO(11L, 1L, "A", 2, "AA", null);
        var b = new TicketUserDTO(12L, 1L, "B", 2, "BB", null);
        var foreign = new TicketUserDTO(12L, 2L, "C", 2, "CC", null);
        when(client.batchTicketUsers(query)).thenReturn(Result.ok(List.of(b, a))).
                thenReturn(Result.ok(List.of(a, b))).
                thenReturn(Result.ok(List.of(foreign, a))).
                thenReturn(Result.ok(List.of(a))).
                thenReturn(Result.ok(null));
        assertEquals(List.of(b, a), service.loadTicketUsers(1L, ids));
        for (int i = 0; i < 4; i++) {
            assertThrows(BusinessException.class, () -> service.loadTicketUsers(1L, ids));
        }
        verify(client, never()).listTicketUsers(any());
    }
}
