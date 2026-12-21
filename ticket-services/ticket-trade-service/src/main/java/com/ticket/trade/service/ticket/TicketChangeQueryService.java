package com.ticket.trade.service.ticket;

import com.ticket.trade.entity.ticket.TicketChange;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public interface TicketChangeQueryService {

    record ChangeOption(Long showTimeId, LocalDateTime showTime, Long categoryId,
                        String categoryName, BigDecimal price, BigDecimal priceDiff) {
    }

    List<ChangeOption> listChangeOptions(String ticketCode, Long userId);

    TicketChange getOwnedChange(String changeNo, Long userId);
}
