package com.ticket.program.service.impl;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.entity.Program;
import com.ticket.program.entity.ProgramShowTime;
import com.ticket.program.entity.Seat;
import com.ticket.program.entity.StockLog;
import com.ticket.program.entity.TicketCategory;
import com.ticket.program.mapper.StockCacheTaskMapper;
import com.ticket.program.mapper.StockReservationMapper;
import com.ticket.program.metrics.StockMetrics;
import com.ticket.program.repository.ProgramRepository;
import com.ticket.program.repository.SeatRepository;
import com.ticket.program.repository.StockLogRepository;
import com.ticket.program.repository.TicketCategoryRepository;
import org.junit.jupiter.api.BeforeEach;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

abstract class StockFixture {

    final ProgramRepository programs = mock(ProgramRepository.class);
    final TicketCategoryRepository categories = mock(TicketCategoryRepository.class);
    final StockLogRepository logs = mock(StockLogRepository.class);
    final SeatRepository seats = mock(SeatRepository.class);
    final StockReservationMapper reservations = mock(StockReservationMapper.class);
    final StockCacheTaskMapper cache = mock(StockCacheTaskMapper.class);
    final ShowTimeResolver shows = mock(ShowTimeResolver.class);
    final SeatLayoutInitializer layout = mock(SeatLayoutInitializer.class);
    final StockMetrics metrics = mock(StockMetrics.class);
    final Program program = Program.builder().id(1L).status(1).build();
    final ProgramShowTime show = new ProgramShowTime(3L, 1L, LocalDateTime.now().plusDays(1), 1);
    final TicketCategory category = new TicketCategory(2L, 1L, "A", BigDecimal.TEN, 10, 3, 0, 1, 3L);
    final StockInventory inventory = new StockInventory(programs, categories, seats, shows);
    final StockDbService db = orderStock(false);

    StockDbService orderStock(boolean conditional) {
        return new StockDbService(inventory, categories, logs, seats, reservations, cache, shows, layout, conditional);
    }

    @BeforeEach
    void openSale() {
        when(programs.findById(1L)).thenReturn(Optional.of(program));
        when(categories.findById(2L)).thenReturn(Optional.of(category));
        when(categories.findByIdForUpdate(2L)).thenReturn(Optional.of(category));
        when(categories.deductStock(eq(2L), anyInt())).thenReturn(1);
        when(categories.increaseStock(eq(2L), anyInt())).thenReturn(1);
        when(shows.resolve(eq(1L), any())).thenReturn(show);
    }

    Seat seat(int row, int column) {
        return new Seat(10L * row + column, 1L, 2L, row + "-" + column, row, column, "A",
                BigDecimal.TEN, Seat.UNSOLD, null, 3L);
    }

    StockDeductRequest order(String number, int quantity) {
        return new StockDeductRequest(1L, 2L, quantity, number, null, SeatMode.NONE, 3L);
    }

    StockLog deduction(String number, String seat) {
        return new StockLog(1L, number, number + ":1", 1L, 2L, 1, StockLog.TYPE_DEDUCT, 2,
                seat.isEmpty() ? "NONE" : "SPECIFIC", seat, null, 3L, show.showTime(), "A", BigDecimal.TEN);
    }

    StockLog release(String number) {
        return new StockLog(2L, number, number + ":2", 1L, 2L, 1, StockLog.TYPE_RELEASE, 3,
                "NONE", "", null, 3L, show.showTime(), "A", BigDecimal.TEN);
    }

    void expect(ResultCode code, org.junit.jupiter.api.function.Executable action) {
        assertEquals(code.getCode(), assertThrows(BusinessException.class, action).getCode());
    }
}
