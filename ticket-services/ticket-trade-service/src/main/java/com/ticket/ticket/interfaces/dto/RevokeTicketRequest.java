package com.ticket.ticket.interfaces.dto;

public record RevokeTicketRequest(
        String qrContent,
        String ticketCode,
        String reason
) {
}
