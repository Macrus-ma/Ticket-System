package com.ticket.order.application;

import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderReservationServiceTest {

    private final List<TicketUserDTO> buyers = List.of(
            new TicketUserDTO(1L, 8L, "甲", 1, "123456789", null),
            new TicketUserDTO(2L, 8L, "乙", 1, "987654321", null));

    @Test
    void preservesBuyerOrderAndDoesNotInventSeats() {
        var seats = List.of(new SeatDTO(1L, "A5", 3, 5, "A", BigDecimal.TEN, 1),
                new SeatDTO(2L, "A2", 3, 2, "A", BigDecimal.TEN, 1));
        var assigned = OrderReservationService.buildTicketSnapshots(buyers, seats, SeatMode.SPECIFIC);
        assertEquals("A-03排-05座", assigned.getFirst().getSeatInfo());
        assertEquals(2L, assigned.getLast().getTicketUserId());
        assertEquals("A-03排-02座", assigned.getLast().getSeatInfo());
        assertThrows(IllegalStateException.class, () ->
                OrderReservationService.buildTicketSnapshots(buyers, seats.subList(0, 1), SeatMode.AUTO));

        var unassigned = OrderReservationService.buildTicketSnapshots(buyers, List.of(), SeatMode.NONE);
        assertTrue(unassigned.stream().allMatch(ticket -> "未指定座位".equals(ticket.getSeatInfo())));
    }

    @Test
    void onlySpecificSelectionAcceptsSeatNumbers() {
        SeatMode.AUTO.validateSelection(null, 2);
        SeatMode.NONE.validateSelection(List.of(), 2);
        SeatMode.SPECIFIC.validateSelection(List.of("A", "B"), 2);
        assertThrows(BusinessException.class, () -> SeatMode.AUTO.validateSelection(List.of("A"), 1));
        assertThrows(BusinessException.class, () -> SeatMode.NONE.validateSelection(List.of("A"), 1));
        assertThrows(BusinessException.class, () -> SeatMode.SPECIFIC.validateSelection(null, 1));
        assertThrows(BusinessException.class, () -> SeatMode.SPECIFIC.validateSelection(List.of("A"), 2));
        assertThrows(BusinessException.class, () -> SeatMode.SPECIFIC.validateSelection(List.of("A", "A"), 2));
    }
}
