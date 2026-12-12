package com.ticket.api.program.dto;

import com.ticket.api.program.enums.SeatMode;

import java.util.List;

/**
 * 扣减库存请求。orderNumber 作为 Redis 预扣记录的业务主键，便于对账与回滚幂等。
 * seatMode=NONE 时走票档余票扣减；SPECIFIC/AUTO 时同时锁定座位（三 Hash + Lua）。
 */
public record StockDeductRequest(
        Long programId,
        Long categoryId,
        Integer quantity,
        String orderNumber,
        List<String> seatNos,
        SeatMode seatMode,
        Long showTimeId
) {

    public StockDeductRequest(Long programId, Long categoryId, Integer quantity, String orderNumber,
                              List<String> seatNos, SeatMode seatMode) {
        this(programId, categoryId, quantity, orderNumber, seatNos, seatMode, null);
    }

    /** 兼容不选座的旧调用方 */
    public static StockDeductRequest noSeat(Long programId, Long categoryId, Integer quantity, String orderNumber) {
        return new StockDeductRequest(programId, categoryId, quantity, orderNumber, null, SeatMode.NONE);
    }
}
