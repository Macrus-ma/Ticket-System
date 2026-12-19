package com.ticket.ticket.interfaces.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 同价改签请求：目标场次 + 目标座位（有座票必须选且只选一个，无座票不传）。
 */
public record ChangeTicketRequest(
        @NotNull(message = "改签目标场次不能为空") Long toShowTimeId,
        List<@NotBlank(message = "座位号不能为空") String> toSeatNos
) {
}
