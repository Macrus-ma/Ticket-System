package com.ticket.api.user.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 限制一次查询为一笔订单的购票人，列表顺序与座位顺序一致。 */
public record TicketUserBatchQuery(
        @NotNull Long userId,
        @NotNull
        @Size(min = 1, max = 6) List<@NotNull Long> ticketUserIds
) {
}
