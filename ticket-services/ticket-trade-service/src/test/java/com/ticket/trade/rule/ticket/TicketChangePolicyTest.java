package com.ticket.trade.rule.ticket;

import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.trade.entity.ticket.Ticket;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class TicketChangePolicyTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2030, 1, 1, 10, 0);

    @Test
    void rejectsAtCutoffAndAfterFirstChange() {
        Ticket ticket = Ticket.builder().
                status(Ticket.STATUS_VALID).
                showTime(NOW.plusHours(2)).
                build();

        assertThat(TicketChangePolicy.rejectionReason(ticket, NOW.minusNanos(1))).isEmpty();
        assertThat(TicketChangePolicy.rejectionReason(ticket, NOW)).contains("开演前 2 小时已截止改签");

        ticket.setChangeCount(1);
        assertThat(TicketChangePolicy.rejectionReason(ticket, NOW)).contains("每张电子票仅可改签一次");
        ticket.setStatus(Ticket.STATUS_USED);
        assertThat(TicketChangePolicy.rejectionReason(ticket, NOW)).contains("已核销的电子票不能改签");
    }

    @Test
    void requiresAnUpcomingShowAndADifferentAvailableCategory() {
        Ticket ticket = Ticket.builder().showTimeId(1L).categoryId(2L).build();
        assertThat(TicketChangePolicy.isAvailable(new ShowTimeDTO(1L, 9L, NOW, 1), NOW)).isFalse();
        assertThat(TicketChangePolicy.isAvailable(new ShowTimeDTO(1L, 9L, NOW.plusHours(1), 1), NOW)).isTrue();

        TicketCategoryDTO current = new TicketCategoryDTO(2L, 9L, "A", BigDecimal.TEN, 5, 1, 1, 1L);
        TicketCategoryDTO available = new TicketCategoryDTO(3L, 9L, "B", BigDecimal.TEN, 5, 1, 1, 1L);
        TicketCategoryDTO soldOut = new TicketCategoryDTO(4L, 9L, "C", BigDecimal.TEN, 5, 0, 1, 1L);
        assertThat(TicketChangePolicy.targetRejectionReason(ticket, 1L, current)).isPresent();
        assertThat(TicketChangePolicy.targetRejectionReason(ticket, 1L, available)).isEmpty();
        assertThat(TicketChangePolicy.targetRejectionReason(ticket, 1L, soldOut)).contains("目标票档已售罄");
    }
}
