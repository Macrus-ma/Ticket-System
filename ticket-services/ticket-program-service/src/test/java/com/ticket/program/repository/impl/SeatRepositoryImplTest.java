package com.ticket.program.repository.impl;

import com.ticket.program.converter.SeatConverter;
import com.ticket.program.entity.Seat;
import com.ticket.program.entity.po.SeatPO;
import com.ticket.program.mapper.SeatMapper;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SeatRepositoryImplTest {

    private final SeatMapper mapper = mock();
    private final SeatConverter converter = mock();
    private final SeatRepositoryImpl repository = new SeatRepositoryImpl(mapper, converter);

    @Test
    void readsTargetAndFullLayoutAndSplitsLargeLayouts() {
        var seat = mock(Seat.class);
        var po = new SeatPO();
        when(mapper.selectList(any())).thenReturn(List.of(po));
        when(mapper.selectCount(any())).thenReturn(1L);
        when(converter.toDomain(po)).thenReturn(seat);
        when(converter.toPO(seat)).thenReturn(po);
        assertEquals(List.of(seat), repository.findSpecific(1L, 2L, 3L, List.of("A1")));
        assertEquals(List.of(seat), repository.findByProgramAndCategory(1L, 2L));
        assertEquals(1, repository.countByProgramAndCategory(1L, 2L));
        repository.batchInsert(Collections.nCopies(501, seat));
        verify(mapper).insertBatch(Collections.nCopies(500, po));
        verify(mapper).insertBatch(List.of(po));
    }

    @Test
    void mutationsRespectScopeAndReturnAffectedRows() {
        var numbers = List.of("A1");
        when(mapper.lockSeats(2L, 3L, numbers, "o")).thenReturn(1);
        when(mapper.sellSeats(2L, 3L, numbers, "o")).thenReturn(1);
        when(mapper.releaseSpecificSeats(2L, 3L, numbers, "o")).thenReturn(1);
        when(mapper.releaseSeats("o")).thenReturn(1);
        when(mapper.confirmSeats("o")).thenReturn(1);
        assertEquals(1, repository.lockSeats(2L, 3L, numbers, "o"));
        assertEquals(1, repository.sellSeats(2L, 3L, numbers, "o"));
        assertEquals(1, repository.releaseSpecificSeats(2L, 3L, numbers, "o"));
        assertEquals(1, repository.releaseSeats("o"));
        assertEquals(1, repository.confirmSeats("o"));
    }

    @Test
    void emptyMutationsDoNotTouchDatabase() {
        repository.batchInsert(null);
        repository.batchInsert(List.of());
        for (List<String> empty : java.util.Arrays.asList(null, List.<String>of())) {
            assertEquals(0, repository.lockSeats(2L, 3L, empty, "o"));
            assertEquals(0, repository.sellSeats(2L, 3L, empty, "o"));
            assertEquals(0, repository.releaseSpecificSeats(2L, 3L, empty, "o"));
        }
        verifyNoInteractions(mapper);
    }
}
