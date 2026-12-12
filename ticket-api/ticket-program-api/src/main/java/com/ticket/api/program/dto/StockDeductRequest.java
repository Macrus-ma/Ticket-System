package com.ticket.api.program.dto;

import com.ticket.api.program.enums.SeatMode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 扣减库存请求。orderNumber 作为 Redis 预扣记录的业务主键，便于对账与回滚幂等。
 * seatMode=NONE 时走票档余票扣减；SPECIFIC/AUTO 时同时锁定座位（三 Hash + Lua）。
 * <p>字段级约束在这里声明，服务端入口用 {@code @Valid} 触发；
 * 选座数量与购票数量一致等跨字段规则由库存应用服务一次性校验。</p>
 */
public record StockDeductRequest(
        @NotNull(message = "节目ID不能为空") Long programId,
        @NotNull(message = "票档ID不能为空") Long categoryId,
        @NotNull(message = "购票数量不能为空")
        @Min(value = 1, message = "单次购票数量必须在 1~6 之间")
        @Max(value = 6, message = "单次购票数量必须在 1~6 之间") Integer quantity,
        @NotBlank(message = "订单号不能为空") String orderNumber,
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
