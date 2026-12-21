package com.ticket.api.ticket.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 下单准入命令：订单服务在真正扣库存前调用票务服务，完成风控评估、验证码挑战与实名限购额度预占。
 * 同一订单号重复调用是幂等的，成功返回后额度已占用；失败不会留下占用。
 */
public record PurchaseAdmissionCommand(
        @NotBlank(message = "订单号不能为空")
        @Size(max = 64) String orderNumber,
        @NotNull(message = "用户ID不能为空") Long userId,
        @NotNull(message = "节目ID不能为空") Long programId,
        Long showTimeId,
        @NotNull(message = "票档ID不能为空") Long categoryId,
        @NotNull(message = "购票数量不能为空")
        @Min(value = 1, message = "购票数量至少为 1")
        @Max(value = 6, message = "单次最多购买 6 张")
        Integer quantity,
        @NotEmpty(message = "购票人不能为空") List<@Valid PurchaseTicketUser> ticketUsers,
        @Size(max = 64, message = "客户端IP长度不能超过 64") String clientIp,
        @Size(max = 128, message = "设备标识长度不能超过 128") String deviceId,
        @Size(max = 64, message = "验证码ID长度不能超过 64") String captchaId,
        @Size(max = 16, message = "验证码长度不能超过 16") String captchaCode,
        @NotNull(message = "额度过期时间不能为空") LocalDateTime expireAt
) {
}
