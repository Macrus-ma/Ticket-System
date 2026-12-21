package com.ticket.program.controller;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.SeatConfirmRequest;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.program.service.ProgramQueryService;
import com.ticket.program.service.ProgramShowTimeService;
import com.ticket.program.service.StockService;
import com.ticket.program.service.TicketStockService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProgramInternalControllerTest {

    private final ProgramQueryService programs = mock(ProgramQueryService.class);
    private final ProgramShowTimeService shows = mock(ProgramShowTimeService.class);
    private final StockService orders = mock(StockService.class);
    private final TicketStockService tickets = mock(TicketStockService.class);
    private final ProgramInternalController api = new ProgramInternalController(programs, shows, orders, tickets);

    @Test
    void orderStockOperationsNeverUseTicketLevelRelease() {
        var request = StockDeductRequest.noSeat(1L, 2L, 1, "order");
        var release = new StockReleaseRequest(1L, 2L, 1, "order");
        var result = mock(StockDeductResult.class);
        when(orders.deduct(request)).thenReturn(result);
        assertSame(result, api.deductStock(request).data());
        api.confirmSeats(new SeatConfirmRequest("order"));
        api.releaseStock(release);
        verify(orders).confirmSeats("order");
        verify(orders).release(release);
        verifyNoInteractions(tickets);
    }

    @Test
    void forwardsTicketOperationsWithoutChangingOperationIds() {
        var request = new TicketStockDeductRequest(1L, 2L, 3L, 1, "order", "change", null);
        var release = new TicketStockReleaseRequest(1L, 2L, 3L, 1, "order", "refund", null);
        var result = mock(StockDeductResult.class);
        when(tickets.ticketDeduct(request)).thenReturn(result);
        assertSame(result, api.deductTicketStock(request).data());
        api.releaseTicketStock(release);
        verify(tickets).ticketRelease(release);
        verifyNoInteractions(orders);
    }

    @Test
    void programAndAvailabilityQueriesPreserveParameters() {
        var detail = mock(ProgramDTO.class);
        when(programs.getProgramDetail(1L)).thenReturn(detail);
        when(programs.searchPrograms(2L, "concert", 3, 4)).thenReturn(List.of(detail));
        var times = List.of(mock(ShowTimeDTO.class));
        var categories = List.of(mock(TicketCategoryDTO.class));
        when(shows.listEnabledShowTimes(1L)).thenReturn(times);
        when(programs.listTicketCategories(1L)).thenReturn(categories);
        assertSame(detail, api.getProgram(1L).data());
        assertEquals(List.of(detail), api.searchPrograms(2L, "concert", 3, 4).data());
        assertEquals(times, api.listShowTimes(1L).data());
        assertEquals(categories, api.listCategories(1L).data());
        verifyNoInteractions(orders, tickets);
    }
}
