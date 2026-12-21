package com.ticket.trade.dto.ticket;

import jakarta.validation.constraints.NotNull;

public record GrantVerifierRequest(
        @NotNull(message = "核销员用户ID不能为空") Long userId,
        Long programId,
        Long showTimeId
) {
}
