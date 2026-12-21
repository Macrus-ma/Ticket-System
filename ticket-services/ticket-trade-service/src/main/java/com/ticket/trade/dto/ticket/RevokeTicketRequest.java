package com.ticket.trade.dto.ticket;

public record RevokeTicketRequest(
        String qrContent,
        String ticketCode,
        String reason
) {
}
