package com.ticket.trade.service.ticket;

import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.trade.entity.ticket.TicketChange;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public interface TicketChangeService {

    record ChangeOption(Long showTimeId, LocalDateTime showTime, Long categoryId,
                               String categoryName, BigDecimal price, BigDecimal priceDiff) {
    }

    TicketChange requestChange(String ticketCode, Long userId, Long toShowTimeId, Long toCategoryId,
                                      List<String> toSeatNos, String channel);

    List<ChangeOption> listChangeOptions(String ticketCode, Long userId);

    TicketChange getOwnedChange(String changeNo, Long userId);

    PayBillDTO queryPayBill(TicketChange change);

    void process(TicketChange change);

    void pollPendingPay(TicketChange change);

    void processRefund(TicketChange change);
}
