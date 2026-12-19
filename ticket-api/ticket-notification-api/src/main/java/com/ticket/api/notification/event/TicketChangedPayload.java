package com.ticket.api.notification.event;

import java.time.LocalDateTime;

/**
 * 电子票改签成功事件。改签前后的场次、票档、座位信息由交易核心在成功事务里快照，
 * 通知服务只负责渲染，不再调用交易核心查询历史票面。
 */
public record TicketChangedPayload(
        String changeNo,
        String ticketCode,
        String programTitle,
        String venueName,
        LocalDateTime fromShowTime,
        LocalDateTime toShowTime,
        String fromCategoryName,
        String toCategoryName,
        String fromSeatInfo,
        String toSeatInfo,
        LocalDateTime changeTime
) {
}
