package com.ticket.trade.service.impl.order;

import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderReservationServiceTest {

    private final List<TicketUserDTO> buyers = List.of(
            new TicketUserDTO(1L, 8L, "甲", 1, "123456789", null),
            new TicketUserDTO(2L, 8L, "乙", 1, "987654321", null));

    @Test
    @DisplayName("按购票顺序生成座位快照，座位不足时明确失败")
    void preservesBuyerOrderAndDoesNotInventSeats() {
        var seats = List.of(new SeatDTO(1L, "A5", 3, 5, "A", BigDecimal.TEN, 1),
                new SeatDTO(2L, "A2", 3, 2, "A", BigDecimal.TEN, 1));
        var assigned = OrderReservationServiceImpl.buildTicketSnapshots(buyers, seats, SeatMode.SPECIFIC);
        assertThat(assigned.getFirst().getSeatInfo()).isEqualTo("A-03排-05座");
        assertThat(assigned.getLast().getTicketUserId()).isEqualTo(2L);
        assertThat(assigned.getLast().getSeatInfo()).isEqualTo("A-03排-02座");
        assertThatThrownBy(() ->
                OrderReservationServiceImpl.buildTicketSnapshots(buyers, seats.subList(0, 1), SeatMode.AUTO)).
                isInstanceOf(IllegalStateException.class);

        var unassigned = OrderReservationServiceImpl.buildTicketSnapshots(buyers, List.of(), SeatMode.NONE);
        assertThat(unassigned).allMatch(ticket -> "未指定座位".equals(ticket.getSeatInfo()));
    }

    @Test
    @DisplayName("只有指定座位模式接受座位号，其他模式拒绝")
    void onlySpecificSelectionAcceptsSeatNumbers() {
        SeatMode.AUTO.validateSelection(null, 2);
        SeatMode.NONE.validateSelection(List.of(), 2);
        SeatMode.SPECIFIC.validateSelection(List.of("A", "B"), 2);
        assertThatThrownBy(() -> SeatMode.AUTO.validateSelection(List.of("A"), 1)).
                isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> SeatMode.NONE.validateSelection(List.of("A"), 1)).
                isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> SeatMode.SPECIFIC.validateSelection(null, 1)).
                isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> SeatMode.SPECIFIC.validateSelection(List.of("A"), 2)).
                isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> SeatMode.SPECIFIC.validateSelection(List.of("A", "A"), 2)).
                isInstanceOf(BusinessException.class);
    }
}
