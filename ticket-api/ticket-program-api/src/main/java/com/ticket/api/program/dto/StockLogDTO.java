package com.ticket.api.program.dto;

import java.time.LocalDateTime;

/**
 * 库存流水摘要（跨服务 DTO）。
 * <p>
 * 订单侧对账只需要判断“该订单有没有扣减/释放、数量与座位模式对不对”，
 * 因此这里只暴露最小字段集，不返回主键、扣减后余量、座位号等内部数据，减少跨服务耦合。
 * </p>
 */
public record StockLogDTO(
        String orderNumber,
        Long programId,
        Long categoryId,
        Integer quantity,
        Integer type,
        String seatMode,
        LocalDateTime createTime,
        Long id
) {

    public StockLogDTO(String orderNumber, Long programId, Long categoryId, Integer quantity, Integer type,
                       String seatMode, LocalDateTime createTime) {
        this(orderNumber, programId, categoryId, quantity, type, seatMode, createTime, null);
    }

    /**
     * 扣减。与节目服务 StockLog.TYPE_DEDUCT 保持一致；
     * 这里重复定义常量是为了让 ticket-api 不反向依赖节目服务的领域类。
     */
    public static final int TYPE_DEDUCT = 1;

    /** 释放。与节目服务 StockLog.TYPE_RELEASE 保持一致。 */
    public static final int TYPE_RELEASE = 2;
}
