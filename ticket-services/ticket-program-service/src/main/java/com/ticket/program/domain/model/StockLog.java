package com.ticket.program.domain.model;

import java.time.LocalDateTime;

/**
 * 库存流水。order_number + type 唯一，是库存操作的数据库侧幂等凭证，也是 Redis 与 DB 对账的依据。
 * seatMode/seatInfo 记录选座信息，取消/退款时据此把座位从锁定或已售回退到未售。
 * createTime 只用于跨服务对账展示（落库时由审计字段填充，写入流水时可能为 null）。
 */
public record StockLog(
        Long id,
        String orderNumber,
        String operationId,
        Long programId,
        Long categoryId,
        Integer quantity,
        Integer type,
        Integer remainAfter,
        String seatMode,
        String seatInfo,
        LocalDateTime createTime,
        Long showTimeId,
        LocalDateTime showTime,
        String categoryName,
        java.math.BigDecimal unitPrice
) {

    /** 扣减 */
    public static final int TYPE_DEDUCT = 1;
    /** 释放 */
    public static final int TYPE_RELEASE = 2;
}
