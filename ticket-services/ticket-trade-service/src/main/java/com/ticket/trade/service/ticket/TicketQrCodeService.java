package com.ticket.trade.service.ticket;

public interface TicketQrCodeService {

    String content(String ticketCode);

    String pngBase64(String content);
}
