package com.ticket.api.ticket.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 下单准入时携带的购票人实名信息。证件号只在服务间传输，票务服务只落哈希与后 4 位。
 */
public record PurchaseTicketUser(
        @NotNull(message = "购票人ID不能为空") Long ticketUserId,
        @NotBlank(message = "购票人姓名不能为空") String name,
        @NotNull(message = "证件类型不能为空") Integer idType,
        @NotBlank(message = "购票人证件号不能为空") String idNumber
) {
}
