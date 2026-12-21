package com.ticket.program.service.impl;

import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.dto.command.TicketCategoryCommand;
import com.ticket.program.entity.Program;
import com.ticket.program.entity.ProgramShowTime;
import com.ticket.program.repository.ProgramRepository;
import com.ticket.program.repository.ProgramShowTimeRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProgramShowTimeServiceImplTest {

    @Test
    void listsOnlyEnabledUpcomingShowsOfExistingProgram() {
        var shows = mock(ProgramShowTimeRepository.class);
        var programs = mock(ProgramRepository.class);
        var service = new ProgramShowTimeServiceImpl(shows, programs, null, null);
        assertThrows(BusinessException.class, () -> service.listEnabledShowTimes(1L));
        verifyNoInteractions(shows);
        when(programs.findById(1L)).thenReturn(Optional.of(mock(Program.class)));
        var now = LocalDateTime.now();
        when(shows.findByProgramId(1L)).thenReturn(List.of(
                new ProgramShowTime(1L, 1L, now.minusDays(1), 1),
                new ProgramShowTime(2L, 1L, now.plusDays(1), 0),
                new ProgramShowTime(3L, 1L, now.plusDays(2), 1)));
        var available = service.listEnabledShowTimes(1L);
        assertEquals(1, available.size());
        assertEquals(now.plusDays(2), available.getFirst().showTime());
    }

    @Test
    void rejectsInvalidCategoryBeforePersistence() {
        var factory = new TicketCategoryFactory(null);
        for (var command : List.of(
                new TicketCategoryCommand("VIP", BigDecimal.TEN, 5, 6, 1),
                new TicketCategoryCommand("VIP", BigDecimal.TEN, 5, 5, 2))) {
            assertThrows(BusinessException.class, () -> factory.build(1L, 2L, List.of(command)));
        }
    }
}
