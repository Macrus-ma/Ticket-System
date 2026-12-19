package com.ticket.ticket.interfaces.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 改签请求：目标场次 + 目标票档（旧客户端不传时按同票档名同价兼容）+ 目标座位 + 可选补款渠道。
 */
public record ChangeTicketRequest(
        @NotNull(message = "改签目标场次不能为空") Long toShowTimeId,
        Long toCategoryId,
        List<@NotBlank(message = "座位号不能为空") String> toSeatNos,
        String channel
) {
}
