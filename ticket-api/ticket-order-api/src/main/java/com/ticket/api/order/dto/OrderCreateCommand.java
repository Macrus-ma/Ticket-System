package com.ticket.api.order.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 创建订单命令。订单服务按用户和 clientToken 使用数据库唯一索引保证下单幂等。
 * seatMode/seatNos 用于选座下单：NONE 不选座，SPECIFIC 指定座位，AUTO 自动配座。
 * <p>内部入口校验此命令，对外入口校验各自的请求 DTO；
 * 购票人数量、座位数量与购票数量一致等跨字段规则由应用服务一次性校验。</p>
 */
public record OrderCreateCommand(
        Long userId,
        @NotNull(message = "节目ID不能为空") Long programId,
        @NotNull(message = "票档ID不能为空") Long categoryId,
        @NotNull(message = "购票数量不能为空")
        @Min(value = 1, message = "购票数量至少为 1")
        @Max(value = 6, message = "单次最多购买 6 张") Integer quantity,
        @NotEmpty(message = "购票人不能为空")
        List<@NotNull(message = "购票人 ID 不能为空") Long> ticketUserIds,
        @NotBlank(message = "clientToken 不能为空")
        @Size(max = 64, message = "clientToken 长度不能超过 64") String clientToken,
        List<@NotBlank(message = "座位号不能为空") String> seatNos,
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
