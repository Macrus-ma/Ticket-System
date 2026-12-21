package com.ticket.api.program.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 按票/改签占座使用的库存扣减请求。operationId 必须由票务售后单生成且全局唯一，
 * 用于多次扣减同一订单时仍然保持幂等；与按订单整单扣减的旧接口互不影响。
 */
public record TicketStockDeductRequest(
        @NotNull(message = "节目ID不能为空") Long programId,
        @NotNull(message = "票档ID不能为空") Long categoryId,
        @NotNull(message = "场次ID不能为空") Long showTimeId,
        @NotNull(message = "扣减数量不能为空")
        @Min(value = 1, message = "扣减数量至少为 1")
        @Max(value = 6, message = "单次扣减最多 6 张") Integer quantity,
        @NotBlank(message = "订单号不能为空")
        @Size(max = 64) String orderNumber,
        @NotBlank(message = "操作号不能为空")
        @Size(max = 96) String operationId,
        List<@NotBlank(message = "座位号不能为空") String> seatNos
) {
}
