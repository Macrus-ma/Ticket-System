package com.ticket.ticket.domain.model;

import java.time.LocalDateTime;

/**
 * 电子票同价改签申请：同一申请号承载“先扣新场次库存再放旧场次”的可重试编排。
 * 状态：1处理中 2成功 3失败（失败已恢复电子票为可入场，且新场次库存已退回/原库存未动）。
 */
public record TicketChange(
        Long id,
        String changeNo,
        Long ticketId,
        String ticketCode,
        String orderNumber,
        Long userId,
        Long programId,
        Long fromShowTimeId,
        Long toShowTimeId,
        Long fromCategoryId,
        Long toCategoryId,
        String fromCategoryName,
        String toCategoryName,
        LocalDateTime fromShowTime,
        LocalDateTime toShowTime,
        String fromSeatNo,
        String toSeatNo,
        String fromSeatInfo,
        String toSeatInfo,
        Integer status,
        String failReason,
        Integer retryCount,
        LocalDateTime nextAttemptAt,
        LocalDateTime completedAt,
        LocalDateTime createTime
) {

    public static final int STATUS_PROCESSING = 1;
    public static final int STATUS_SUCCESS = 2;
    public static final int STATUS_FAILED = 3;
}
