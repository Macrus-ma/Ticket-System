package com.ticket.trade.service.ticket;

import com.ticket.trade.entity.ticket.TicketChange;

import java.util.List;

public interface TicketChangeService {

    TicketChange requestChange(String ticketCode, Long userId, Long toShowTimeId, Long toCategoryId,
                              List<String> toSeatNos, String channel);

    void process(TicketChange change);
}
