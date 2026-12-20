package com.ticket.api.ticket.dto;

import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 内部改签命令：userId 由调用方通过查询参数传入，服务端校验票归属。
 */
public record TicketChangeCommandDTO(
        @NotNull(message = "改签目标场次不能为空") Long toShowTimeId,
        Long toCategoryId,
        List<String> toSeatNos,
        String channel
) {
}
