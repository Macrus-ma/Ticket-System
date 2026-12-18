package com.ticket.ticket.interfaces.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record VerifyTicketRequest(
        String qrContent,
        String ticketCode,
        @NotBlank(message = "观演人姓名不能为空") String holderName,
        @NotBlank(message = "证件后4位不能为空")
        @Size(min = 4, max = 4, message = "证件后4位必须为4位") String idLast4
) {
}
