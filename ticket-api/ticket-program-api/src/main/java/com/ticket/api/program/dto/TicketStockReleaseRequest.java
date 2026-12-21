package com.ticket.api.program.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 按票退票/改签释放库存请求。operationId 由票务售后单生成并全局唯一，支持同一订单多次部分释放。
 */
public record TicketStockReleaseRequest(
        @NotNull(message = "节目ID不能为空") Long programId,
        @NotNull(message = "票档ID不能为空") Long categoryId,
        @NotNull(message = "场次ID不能为空") Long showTimeId,
        @NotNull(message = "释放数量不能为空")
        @Min(value = 1, message = "释放数量至少为 1")
        @Max(value = 6, message = "单次释放最多 6 张") Integer quantity,
        @NotBlank(message = "订单号不能为空")
        @Size(max = 64) String orderNumber,
        @NotBlank(message = "操作号不能为空")
        @Size(max = 96) String operationId,
        List<@NotBlank(message = "座位号不能为空") String> seatNos
) {
}
