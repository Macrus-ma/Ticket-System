package com.ticket.order.interfaces.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 下单请求。userId 不在这里接收，只能来自网关 Header，防止客户端伪造用户身份。
 * 选座下单时 seatMode=SPECIFIC 并携带 seatNos，或 seatMode=AUTO 由服务端自动配座。
 */
public record CreateOrderRequest(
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
        Long showTimeId,
        @Size(max = 64, message = "验证码ID长度不能超过 64") String captchaId,
        @Size(max = 16, message = "验证码长度不能超过 16") String captchaCode
) {
}
