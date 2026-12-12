package com.ticket.api.order.dto;

import java.util.List;

/**
 * 创建订单命令。clientToken 由前端生成，用于下单幂等（Redis 防重 + 数据库唯一索引双保险）。
 * seatMode/seatNos 用于选座下单：NONE 不选座，SPECIFIC 指定座位，AUTO 自动配座。
 */
public record OrderCreateCommand(
        Long userId,
        Long programId,
        Long categoryId,
        Integer quantity,
        List<Long> ticketUserIds,
        String clientToken,
        List<String> seatNos,
        String seatMode,
        Long showTimeId
) {

    public OrderCreateCommand(Long userId, Long programId, Long categoryId, Integer quantity,
                              List<Long> ticketUserIds, String clientToken, List<String> seatNos, String seatMode) {
        this(userId, programId, categoryId, quantity, ticketUserIds, clientToken, seatNos, seatMode, null);
    }

    /** 兼容不选座的内部调用方（AI 助手） */
    public OrderCreateCommand(Long userId, Long programId, Long categoryId, Integer quantity,
                              List<Long> ticketUserIds, String clientToken) {
        this(userId, programId, categoryId, quantity, ticketUserIds, clientToken, null, "NONE", null);
    }
}
